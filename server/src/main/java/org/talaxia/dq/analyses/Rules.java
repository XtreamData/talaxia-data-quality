package org.talaxia.dq.analyses;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.talaxia.dq.Times;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Business rules (0.7.0), as tdq-studio-se's DQ rules: a SQL condition every valid row meets, a criticality from 1 to 5,
 * an optional join. Two libraries: the installation's (shared by every project, managed by administrators; ref
 * {@code i:<id>}) and each project's own (managed by its Data Stewards; ref {@code p:<id>}).
 *
 * <p>
 * The condition is written in the database's own SQL. Without a join its columns are the table's (alias {@code a}).
 * With a join to a table of the same connection the condition may use both, qualified {@code a.} and {@code b.}: a row
 * meets the rule when a row of the joined table matches it on the paired columns and the condition holds. With a join to
 * another connection (project rules only) a row meets the rule when its condition holds and a row with the same key
 * exists in the other table, checked by Data Quality on the key sets (at most 200,000 each).
 */
@Service
public class Rules {

    /** A join: the other table (connectionId null: the analysis's connection; container null: the analysis's), paired columns. */
    public record Join(Long connectionId, String containerKind, String container, String table, List<String> columnsA, List<String> columnsB) {
    }

    public record Rule(String ref, long id, Long projectId, String name, String folder, String description, int criticality, String condition,
            Join join, String copiedFrom, String updatedAt, String updatedBy) {
        public boolean installation() {
            return projectId == null;
        }
    }

    public record Body(String name, String folder, String description, Integer criticality, String condition, Join join, String copiedFrom) {
    }

    private final JdbcClient db;
    private final ObjectMapper json;

    public Rules(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    private RowMapper<Rule> row() {
        return (rs, n) -> {
            Long project = rs.getObject("project_id") == null ? null : rs.getLong("project_id");
            String j = rs.getString("join_def");
            Join join;
            try {
                join = j == null ? null : json.readValue(j, Join.class);
            } catch (JsonProcessingException e) {
                throw new IllegalStateException("A rule's join in dq.db could not be read: " + e.getOriginalMessage());
            }
            return new Rule((project == null ? "i:" : "p:") + rs.getLong("id"), rs.getLong("id"), project, rs.getString("name"), rs.getString("folder"),
                    rs.getString("description"), rs.getInt("criticality"), rs.getString("condition"), join, rs.getString("copied_from"),
                    rs.getString("updated_at"), rs.getString("updated_by"));
        };
    }

    public List<Rule> installation() {
        return db.sql("SELECT * FROM rules WHERE project_id IS NULL ORDER BY folder COLLATE NOCASE, name COLLATE NOCASE").query(row()).list();
    }

    public List<Rule> of(long projectId) {
        return db.sql("SELECT * FROM rules WHERE project_id = ? ORDER BY folder COLLATE NOCASE, name COLLATE NOCASE").param(projectId).query(row()).list();
    }

    /** A rule a project may use: one of the installation's, or its own. */
    public Optional<Rule> find(long projectId, String ref) {
        if (ref == null || ref.length() < 3) return Optional.empty();
        long id;
        try {
            id = Long.parseLong(ref.substring(2));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
        if (ref.startsWith("i:")) return db.sql("SELECT * FROM rules WHERE id = ? AND project_id IS NULL").param(id).query(row()).optional();
        if (ref.startsWith("p:")) return db.sql("SELECT * FROM rules WHERE id = ? AND project_id = ?").params(id, projectId).query(row()).optional();
        return Optional.empty();
    }

    public Optional<Rule> installationRule(long id) {
        return db.sql("SELECT * FROM rules WHERE id = ? AND project_id IS NULL").param(id).query(row()).optional();
    }

    /** Creates a rule: projectId null for the installation's library. */
    public Rule create(Long projectId, Body raw, String by) {
        Body b = check(raw, projectId == null);
        taken(projectId, b.name(), -1);
        String now = Times.now();
        db.sql("""
                INSERT INTO rules (project_id, name, folder, description, criticality, condition, join_def, copied_from, created_at, created_by, updated_at,
                    updated_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(projectId, b.name(), b.folder(), b.description(), b.criticality(), b.condition(), write(b.join()), b.copiedFrom(), now, by, now, by)
                .update();
        long id = db.sql("SELECT max(id) FROM rules").query(Long.class).single();
        return db.sql("SELECT * FROM rules WHERE id = ?").param(id).query(row()).single();
    }

    public Rule update(Long projectId, long id, Body raw, String by) {
        Body b = check(raw, projectId == null);
        taken(projectId, b.name(), id);
        db.sql("""
                UPDATE rules SET name = ?, folder = ?, description = ?, criticality = ?, condition = ?, join_def = ?, updated_at = ?, updated_by = ?
                WHERE id = ? AND project_id IS ?""")
                .params(b.name(), b.folder(), b.description(), b.criticality(), b.condition(), write(b.join()), Times.now(), by, id, projectId).update();
        return db.sql("SELECT * FROM rules WHERE id = ?").param(id).query(row()).single();
    }

    public boolean delete(Long projectId, long id) {
        return db.sql("DELETE FROM rules WHERE id = ? AND project_id IS ?").params(id, projectId).update() > 0;
    }

    private void taken(Long projectId, String name, long except) {
        if (db.sql("SELECT count(*) FROM rules WHERE project_id IS ? AND name = ? AND id <> ?").params(projectId, name, except).query(Long.class)
                .single() > 0) {
            throw new IllegalStateException((projectId == null ? "The installation" : "The project") + " already has a rule " + name + ".");
        }
    }

    private String write(Join j) {
        try {
            return j == null ? null : json.writeValueAsString(j);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------------------------------------------ checks

    /** Checks a rule and completes it. installation: no join to another connection (a connection belongs to a project). */
    public static Body check(Body b, boolean installation) {
        String name = Analyses.trim(b.name());
        if (name == null) throw new IllegalArgumentException("A rule needs a name.");
        if (name.length() > 80) throw new IllegalArgumentException("A rule name has at most 80 characters.");
        String folder = Analyses.folder(b.folder());
        String description = Analyses.trim(b.description());
        if (description != null && description.length() > 2000) throw new IllegalArgumentException("A description has at most 2000 characters.");
        int criticality = b.criticality() == null ? 3 : b.criticality();
        if (criticality < 1 || criticality > 5) throw new IllegalArgumentException("Criticality is from 1 to 5.");
        String condition = condition(b.condition());
        Join join = join(b.join(), installation);
        if (condition == null && join == null) throw new IllegalArgumentException("A rule needs a condition, a join, or both.");
        return new Body(name, folder, description, criticality, condition, join, Analyses.trim(b.copiedFrom()));
    }

    /** One SQL condition, as a row filter: no ; and no comments. */
    static String condition(String raw) {
        String c = Analyses.trim(raw);
        if (c == null) return null;
        if (c.length() > 4000) throw new IllegalArgumentException("A condition has at most 4000 characters.");
        if (c.contains(";") || c.contains("--") || c.contains("/*")) throw new IllegalArgumentException("A condition is one SQL condition: no ; and no comments.");
        if (c.toUpperCase(Locale.ROOT).startsWith("WHERE ")) c = c.substring(6).strip();
        return c;
    }

    static Join join(Join j, boolean installation) {
        if (j == null || Analyses.trim(j.table()) == null) return null;
        if (installation && j.connectionId() != null) {
            throw new IllegalArgumentException("An installation rule joins a table of the analysis's own connection: connections belong to projects.");
        }
        String kind = j.containerKind() == null ? null : j.containerKind();
        if (kind != null && !List.of("schema", "catalog", "none").contains(kind)) throw new IllegalArgumentException("containerKind: schema, catalog or none.");
        List<String> a = names(j.columnsA());
        List<String> b = names(j.columnsB());
        if (a.isEmpty()) throw new IllegalArgumentException("Pair at least one column of the table with one of the joined table.");
        if (a.size() != b.size()) throw new IllegalArgumentException("Pair each column of the table with one of the joined table.");
        if (a.size() > 5) throw new IllegalArgumentException("A join pairs at most 5 columns.");
        return new Join(j.connectionId(), kind, Analyses.trim(j.container()), j.table().strip(), a, b);
    }

    private static List<String> names(List<String> raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String n : raw) {
            if (n == null || n.isBlank()) throw new IllegalArgumentException("A joined column has no name.");
            out.add(n.strip());
        }
        return out;
    }
}
