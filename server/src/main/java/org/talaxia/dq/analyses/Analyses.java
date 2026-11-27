package org.talaxia.dq.analyses;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.talaxia.dq.Times;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * A project's column analyses: a table of one of its connections, the columns chosen and each column's indicators, a
 * row filter and how many values frequency tables keep. Every save is a new version, kept, so a run can name the version
 * it ran.
 */
@Service
public class Analyses {

    /**
     * A column of the analysis, as the table had it when it was chosen. defaultValue: compared by Default value count;
     * countsOnly: frequency tables keep counts, no values (personal data).
     */
    public record ColumnDef(String name, String type, Integer size, Integer scale, Boolean nullable, String kind, String defaultValue,
            Boolean countsOnly, List<String> indicators, List<String> patterns) {
        public List<String> patternRefs() {
            return patterns == null ? List.of() : patterns;
        }

        public Indicators.Kind kindValue() {
            try {
                return Indicators.Kind.valueOf(kind == null ? "OTHER" : kind);
            } catch (IllegalArgumentException e) {
                return Indicators.Kind.OTHER;
            }
        }

        public boolean hidden() {
            return Boolean.TRUE.equals(countsOnly);
        }
    }

    /** The kinds of analysis; match and correlation come in later releases. */
    public static final List<String> KINDS = List.of("column", "redundancy", "dependency", "match", "correlation", "rules");

    /**
     * A redundancy analysis: the values of key columns of table A (the analysis's table) looked for in table B, which may
     * be of another connection of the project. columnsA and columnsB are paired in order. directions: AB (A in B), BA or
     * BOTH.
     */
    public record Redundancy(Long connectionId, String containerKind, String container, String table, List<String> columnsA, List<String> columnsB,
            String directions) {
        public boolean ab() {
            return !"BA".equals(directions);
        }

        public boolean ba() {
            return !"AB".equals(directions);
        }
    }

    /** A functional dependency: the determinant column should decide the dependent one (each postal code one city). */
    public record Pair(String determinant, String dependent) {
        /** How results name the dependency. */
        public String key() {
            return determinant + " \u2192 " + dependent;
        }
    }

    /** A functional dependency analysis: its dependencies; includeNulls: a null is a value, else rows with a null are skipped. */
    public record Dependency(List<Pair> pairs, Boolean includeNulls) {
        public boolean nulls() {
            return Boolean.TRUE.equals(includeNulls);
        }
    }

    /** A blocking key part: a column and a function (n: of the first or last n characters). */
    public record BlockingKey(String column, String function, Integer n) {
    }

    /** A column of a match rule: its similarity function, its weight, and how nulls compare: NONE (match nothing), NULLS (match nulls), ANY. */
    public record RuleColumn(String column, String function, Double weight, String nulls) {
    }

    /** A match rule: a pair matches when its weighted similarity reaches the threshold; below confident it is to review. */
    public record Rule(String name, List<RuleColumn> columns, Double threshold, Double confident) {
    }

    /**
     * A match analysis: the key columns that fetch a group's rows again, the blocking key (its parts joined), the rules
     * (a pair matches when any rule does), the date column that picks the most recent row as master, and a sample (every
     * nth row) for tables over the row limit.
     */
    public record Match(List<String> keyColumns, List<BlockingKey> blocking, List<Rule> rules, String dateColumn, Integer sampleEvery) {
        /** Every column the run reads: keys, blocking, rules, date. */
        public List<String> columns() {
            java.util.LinkedHashSet<String> c = new java.util.LinkedHashSet<>(keyColumns);
            blocking.forEach(b -> c.add(b.column()));
            rules.forEach(r -> r.columns().forEach(x -> c.add(x.column())));
            if (dateColumn != null) c.add(dateColumn);
            return List.copyOf(c);
        }
    }

    /**
     * A correlation (tdq-studio-se's column set correlations): NOMINAL counts the combinations of the group columns;
     * NUMERIC gives per group the count, minimum, average and maximum of a number (the measure); DATE the first and last
     * date. countsOnly: the groups' values are not kept, only their figures.
     */
    public record CorrelationItem(String kind, List<String> groupBy, String measure, Boolean countsOnly) {
        /** How results name it: the group columns, then the measure, joined by ×. */
        public String key() {
            return String.join(" \u00d7 ", groupBy) + (measure == null ? "" : " \u00d7 " + measure);
        }

        public boolean hidden() {
            return Boolean.TRUE.equals(countsOnly);
        }
    }

    /** A correlation analysis: its correlations, each run on its own. */
    public record Correlation(List<CorrelationItem> items) {
    }

    /** A table analysis: the business rules it checks, by reference (i:<id> the installation's, p:<id> the project's). */
    public record RuleSet(List<String> refs) {
    }

    /** What an analysis runs: the columns of a column analysis, or its redundancy, dependencies, matching, correlations or rules. */
    public record Definition(List<ColumnDef> columns, String rowFilter, int frequencyValues, Redundancy redundancy, Dependency dependency,
            Match match, Correlation correlation, RuleSet rules) {
        public Definition(List<ColumnDef> columns, String rowFilter, int frequencyValues) {
            this(columns, rowFilter, frequencyValues, null, null, null, null, null);
        }

        public Definition(List<ColumnDef> columns, String rowFilter, int frequencyValues, Redundancy redundancy, Dependency dependency, Match match) {
            this(columns, rowFilter, frequencyValues, redundancy, dependency, match, null, null);
        }

        public Definition(List<ColumnDef> columns, String rowFilter, int frequencyValues, Redundancy redundancy, Dependency dependency, Match match,
                Correlation correlation) {
            this(columns, rowFilter, frequencyValues, redundancy, dependency, match, correlation, null);
        }

        public Definition {
            columns = columns == null ? List.of() : columns;
        }

        /** column, redundancy, dependency or match. */
        public static String kindOf(Definition d) {
            return d.redundancy() != null ? "redundancy" : d.dependency() != null ? "dependency" : d.match() != null ? "match"
                    : d.correlation() != null ? "correlation" : d.rules() != null ? "rules" : "column";
        }
    }

    /** What a Data Steward sends. kind: column (the default), redundancy or dependency. containerKind: schema, catalog (MySQL) or none. */
    public record Body(String name, String folder, String kind, Long connectionId, String containerKind, String container, String table,
            List<ColumnDef> columns, String rowFilter, Integer frequencyValues, Redundancy redundancy, Dependency dependency, Match match,
            Correlation correlation, RuleSet rules) {
        public String kindValue() {
            return kind == null || kind.isBlank() ? "column" : kind;
        }
    }

    public record Analysis(long id, long projectId, String name, String folder, String kind, long connectionId, String containerKind, String container,
            String table, Definition definition, int version, String createdAt, String createdBy, String updatedAt, String updatedBy) {
    }

    private final JdbcClient db;
    private final ObjectMapper json;

    public Analyses(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    private RowMapper<Analysis> row() {
        return (rs, n) -> new Analysis(rs.getLong("id"), rs.getLong("project_id"), rs.getString("name"), rs.getString("folder"),
                rs.getString("kind"), rs.getLong("connection_id"), rs.getString("container_kind"), rs.getString("container"), rs.getString("table_name"),
                read(rs.getString("definition")), rs.getInt("version"), rs.getString("created_at"), rs.getString("created_by"),
                rs.getString("updated_at"), rs.getString("updated_by"));
    }

    public List<Analysis> of(long projectId) {
        return db.sql("SELECT * FROM analyses WHERE project_id = ? ORDER BY folder COLLATE NOCASE, name COLLATE NOCASE").param(projectId).query(row()).list();
    }

    public Optional<Analysis> find(long projectId, long id) {
        return db.sql("SELECT * FROM analyses WHERE project_id = ? AND id = ?").params(projectId, id).query(row()).optional();
    }

    /** The definition of a version, as it was saved. */
    public Optional<Definition> version(long analysisId, int version) {
        return db.sql("SELECT definition FROM analysis_versions WHERE analysis_id = ? AND version = ?").params(analysisId, version)
                .query(String.class).optional().map(this::read);
    }

    public long usingConnection(long connectionId) {
        return db.sql("SELECT count(*) FROM analyses WHERE connection_id = ?").param(connectionId).query(Long.class).single();
    }

    @Transactional
    public Analysis create(long projectId, Body b, Definition d, String by) {
        taken(projectId, b.name(), -1);
        String now = Times.now();
        db.sql("""
                INSERT INTO analyses (project_id, name, folder, kind, connection_id, container_kind, container, table_name, definition, version,
                    created_at, created_by, updated_at, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?)""")
                .params(projectId, b.name(), b.folder(), Definition.kindOf(d), b.connectionId(), b.containerKind(), b.container(), b.table(), write(d), now, by, now, by)
                .update();
        long id = db.sql("SELECT id FROM analyses WHERE project_id = ? AND name = ?").params(projectId, b.name()).query(Long.class).single();
        snapshot(id, by);
        return find(projectId, id).orElseThrow();
    }

    @Transactional
    public Analysis update(long projectId, long id, Body b, Definition d, String by) {
        taken(projectId, b.name(), id);
        db.sql("""
                UPDATE analyses SET name = ?, folder = ?, kind = ?, connection_id = ?, container_kind = ?, container = ?, table_name = ?, definition = ?,
                    version = version + 1, updated_at = ?, updated_by = ?
                WHERE project_id = ? AND id = ?""")
                .params(b.name(), b.folder(), Definition.kindOf(d), b.connectionId(), b.containerKind(), b.container(), b.table(), write(d), Times.now(), by, projectId, id)
                .update();
        snapshot(id, by);
        return find(projectId, id).orElseThrow();
    }

    /** Moves an analysis to another folder or renames it: no new version (what it runs is the same). */
    public Analysis move(long projectId, long id, String name, String folder) {
        taken(projectId, name, id);
        db.sql("UPDATE analyses SET name = ?, folder = ? WHERE project_id = ? AND id = ?").params(name, folder, projectId, id).update();
        return find(projectId, id).orElseThrow();
    }

    public boolean delete(long projectId, long id) {
        return db.sql("DELETE FROM analyses WHERE project_id = ? AND id = ?").params(projectId, id).update() > 0;
    }

    private void snapshot(long id, String by) {
        db.sql("""
                INSERT INTO analysis_versions (analysis_id, version, kind, connection_id, container_kind, container, table_name, definition, saved_at, saved_by)
                SELECT id, version, kind, connection_id, container_kind, container, table_name, definition, ?, ? FROM analyses WHERE id = ?""")
                .params(Times.now(), by, id).update();
    }

    private void taken(long projectId, String name, long except) {
        if (db.sql("SELECT count(*) FROM analyses WHERE project_id = ? AND name = ? AND id <> ?").params(projectId, name, except)
                .query(Long.class).single() > 0) {
            throw new IllegalStateException("The project already has an analysis " + name + ".");
        }
    }

    /** A name free in the project: "Customers profile (copy)", "(copy 2)" ... */
    public String freeName(long projectId, String base) {
        String name = base + " (copy)";
        for (int n = 2; db.sql("SELECT count(*) FROM analyses WHERE project_id = ? AND name = ?").params(projectId, name).query(Long.class).single() > 0; n++) {
            name = base + " (copy " + n + ")";
        }
        return name;
    }

    private Definition read(String text) {
        try {
            return json.readValue(text, Definition.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("An analysis definition in dq.db could not be read: " + e.getOriginalMessage());
        }
    }

    private String write(Definition d) {
        try {
            return json.writeValueAsString(d);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------------------------------------------------ checks

    public static String name(String raw) {
        String n = trim(raw);
        if (n == null) throw new IllegalArgumentException("An analysis needs a name.");
        if (n.length() > 80) throw new IllegalArgumentException("An analysis name has at most 80 characters.");
        return n;
    }

    /** A folder path: names separated by /, each at most 60 characters; "" is the Analyses folder itself. */
    public static String folder(String raw) {
        String f = trim(raw);
        if (f == null) return "";
        List<String> parts = new ArrayList<>();
        for (String p : f.split("/")) {
            String t = p.strip();
            if (t.isEmpty()) continue;
            if (t.length() > 60) throw new IllegalArgumentException("A folder name has at most 60 characters.");
            parts.add(t);
        }
        if (parts.size() > 5) throw new IllegalArgumentException("Folders go at most 5 deep.");
        return String.join("/", parts);
    }

    /** Checks what the kind runs and completes it: the definition to keep. */
    public static Definition definition(Body b, int defaultFrequencyValues) {
        return switch (b.kindValue()) {
            case "column" -> columnDefinition(b, defaultFrequencyValues);
            case "redundancy" -> new Definition(List.of(), null, 20, redundancy(b.redundancy()), null, null);
            case "dependency" -> new Definition(List.of(), rowFilter(b.rowFilter()), frequencyValues(b, defaultFrequencyValues), null,
                    dependency(b.dependency()), null);
            case "match" -> new Definition(List.of(), rowFilter(b.rowFilter()), 20, null, null, match(b.match()));
            case "correlation" -> new Definition(List.of(), rowFilter(b.rowFilter()), frequencyValues(b, defaultFrequencyValues), null, null, null,
                    correlation(b.correlation()));
            case "rules" -> new Definition(List.of(), rowFilter(b.rowFilter()), 20, null, null, null, null, ruleSet(b.rules()));
            default -> throw new IllegalArgumentException("kind: column, redundancy, dependency, match, correlation or rules.");
        };
    }

    static Redundancy redundancy(Redundancy r) {
        if (r == null) throw new IllegalArgumentException("A redundancy analysis needs table B and its key columns.");
        if (r.connectionId() == null) throw new IllegalArgumentException("Choose the connection of table B.");
        if (trim(r.table()) == null) throw new IllegalArgumentException("Choose table B.");
        String kind = r.containerKind() == null ? "none" : r.containerKind();
        if (!List.of("schema", "catalog", "none").contains(kind)) throw new IllegalArgumentException("containerKind: schema, catalog or none.");
        if (!"none".equals(kind) && trim(r.container()) == null) throw new IllegalArgumentException("Choose the schema of table B.");
        List<String> a = names(r.columnsA(), "A");
        List<String> b = names(r.columnsB(), "B");
        if (a.size() != b.size()) throw new IllegalArgumentException("Pair each key column of A with one of B: A has " + a.size() + ", B " + b.size() + ".");
        if (a.size() > 10) throw new IllegalArgumentException("A key has at most 10 columns.");
        String dirs = r.directions() == null ? "BOTH" : r.directions();
        if (!List.of("AB", "BA", "BOTH").contains(dirs)) throw new IllegalArgumentException("directions: AB, BA or BOTH.");
        return new Redundancy(r.connectionId(), kind, "none".equals(kind) ? null : trim(r.container()), trim(r.table()), a, b, dirs);
    }

    private static List<String> names(List<String> raw, String table) {
        if (raw == null || raw.isEmpty()) throw new IllegalArgumentException("Choose the key columns of table " + table + ".");
        List<String> out = new ArrayList<>();
        for (String n : raw) {
            if (n == null || n.isBlank()) throw new IllegalArgumentException("A key column of table " + table + " has no name.");
            if (out.contains(n)) throw new IllegalArgumentException("The column " + n + " of table " + table + " is chosen twice.");
            out.add(n);
        }
        return List.copyOf(out);
    }

    static Dependency dependency(Dependency d) {
        if (d == null || d.pairs() == null || d.pairs().isEmpty()) throw new IllegalArgumentException("Add at least one dependency.");
        if (d.pairs().size() > 100) throw new IllegalArgumentException("An analysis has at most 100 dependencies.");
        List<Pair> out = new ArrayList<>();
        for (Pair p : d.pairs()) {
            if (p == null || trim(p.determinant()) == null || trim(p.dependent()) == null) {
                throw new IllegalArgumentException("A dependency needs a determinant and a dependent column.");
            }
            if (p.determinant().equals(p.dependent())) throw new IllegalArgumentException(p.determinant() + " can't decide itself.");
            Pair c = new Pair(p.determinant(), p.dependent());
            if (out.contains(c)) throw new IllegalArgumentException(c.key() + " is there twice.");
            out.add(c);
        }
        return new Dependency(List.copyOf(out), d.nulls());
    }

    static RuleSet ruleSet(RuleSet r) {
        if (r == null || r.refs() == null || r.refs().isEmpty()) throw new IllegalArgumentException("Choose at least one rule.");
        List<String> refs = new ArrayList<>(new LinkedHashSet<>(r.refs()));
        if (refs.size() > 200) throw new IllegalArgumentException("A table analysis checks at most 200 rules.");
        for (String ref : refs) {
            if (ref == null || !ref.matches("[ip]:\\d+")) throw new IllegalArgumentException("There is no rule " + ref + ".");
        }
        return new RuleSet(List.copyOf(refs));
    }

    static Correlation correlation(Correlation c) {
        if (c == null || c.items() == null || c.items().isEmpty()) throw new IllegalArgumentException("Add at least one correlation.");
        if (c.items().size() > 50) throw new IllegalArgumentException("An analysis has at most 50 correlations.");
        List<CorrelationItem> out = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (CorrelationItem i : c.items()) {
            if (i == null) throw new IllegalArgumentException("A correlation is empty.");
            String kind = i.kind() == null ? "" : i.kind().toUpperCase(Locale.ROOT);
            if (!List.of("NOMINAL", "NUMERIC", "DATE").contains(kind)) throw new IllegalArgumentException("A correlation is NOMINAL, NUMERIC or DATE.");
            List<String> groups = i.groupBy() == null ? List.of() : i.groupBy().stream().filter(x -> x != null && !x.isBlank()).distinct().toList();
            String measure = trim(i.measure());
            if ("NOMINAL".equals(kind)) {
                if (groups.size() < 2) throw new IllegalArgumentException("A nominal correlation needs two columns or more.");
                measure = null;
            } else {
                if (groups.isEmpty()) throw new IllegalArgumentException("A " + kind.toLowerCase(Locale.ROOT) + " correlation needs a column to group by.");
                if (measure == null) throw new IllegalArgumentException("A " + kind.toLowerCase(Locale.ROOT) + " correlation needs its "
                        + ("NUMERIC".equals(kind) ? "number" : "date") + " column.");
                if (groups.contains(measure)) throw new IllegalArgumentException(measure + " can't be grouped by and measured.");
            }
            if (groups.size() > 5) throw new IllegalArgumentException("A correlation groups by at most 5 columns.");
            CorrelationItem item = new CorrelationItem(kind, List.copyOf(groups), measure, i.hidden());
            if (!keys.add(item.key())) throw new IllegalArgumentException(item.key() + " is there twice.");
            out.add(item);
        }
        return new Correlation(List.copyOf(out));
    }

    public static Match match(Match m) {
        if (m == null) throw new IllegalArgumentException("A match analysis needs its blocking key and rules.");
        List<String> keys = m.keyColumns() == null ? List.of() : new ArrayList<>(new LinkedHashSet<>(m.keyColumns()));
        if (keys.stream().anyMatch(k -> k == null || k.isBlank())) throw new IllegalArgumentException("A key column has no name.");
        if (keys.size() > 10) throw new IllegalArgumentException("A key has at most 10 columns.");
        if (m.blocking() == null || m.blocking().isEmpty()) throw new IllegalArgumentException("Add a blocking key: only rows with the same key are compared.");
        if (m.blocking().size() > 5) throw new IllegalArgumentException("A blocking key has at most 5 parts.");
        List<BlockingKey> blocking = new ArrayList<>();
        for (BlockingKey b : m.blocking()) {
            if (b == null || trim(b.column()) == null) throw new IllegalArgumentException("A blocking key part needs a column.");
            MatchFunctions.Function f = MatchFunctions.find(b.function()).filter(MatchFunctions.Function::blocking)
                    .orElseThrow(() -> new IllegalArgumentException("There is no blocking function " + b.function() + "."));
            Integer n = null;
            if (f.needsN()) {
                n = b.n() == null ? 3 : b.n();
                if (n < 1 || n > 50) throw new IllegalArgumentException("First or last n characters: n from 1 to 50.");
            }
            blocking.add(new BlockingKey(b.column(), f.id(), n));
        }
        if (m.rules() == null || m.rules().isEmpty()) throw new IllegalArgumentException("Add a match rule.");
        if (m.rules().size() > 5) throw new IllegalArgumentException("A match analysis has at most 5 rules.");
        List<Rule> rules = new ArrayList<>();
        int k = 0;
        for (Rule r : m.rules()) {
            k++;
            if (r == null || r.columns() == null || r.columns().isEmpty()) throw new IllegalArgumentException("Rule " + k + " compares no column.");
            if (r.columns().size() > 20) throw new IllegalArgumentException("A rule compares at most 20 columns.");
            List<RuleColumn> cols = new ArrayList<>();
            for (RuleColumn c : r.columns()) {
                if (c == null || trim(c.column()) == null) throw new IllegalArgumentException("A column of rule " + k + " has no name.");
                MatchFunctions.Function f = MatchFunctions.find(c.function()).filter(MatchFunctions.Function::rule)
                        .orElseThrow(() -> new IllegalArgumentException("There is no matching function " + c.function() + "."));
                double w = c.weight() == null ? 1 : c.weight();
                if (!(w > 0) || w > 100) throw new IllegalArgumentException("A weight is above 0, at most 100.");
                String nulls = c.nulls() == null ? "NONE" : c.nulls();
                if (!List.of("NONE", "NULLS", "ANY").contains(nulls)) throw new IllegalArgumentException("nulls: NONE, NULLS or ANY.");
                cols.add(new RuleColumn(c.column(), f.id(), w, nulls));
            }
            double t = r.threshold() == null ? 0.85 : r.threshold();
            double conf = r.confident() == null ? Math.max(t, 0.95) : r.confident();
            if (t <= 0 || t > 1) throw new IllegalArgumentException("A threshold is above 0, at most 1.");
            if (conf < t || conf > 1) throw new IllegalArgumentException("The confident threshold is from the rule's threshold to 1.");
            String name = trim(r.name()) == null ? "Rule " + k : trim(r.name());
            if (name.length() > 40) throw new IllegalArgumentException("A rule name has at most 40 characters.");
            rules.add(new Rule(name, List.copyOf(cols), t, conf));
        }
        Integer sample = m.sampleEvery();
        if (sample != null && sample <= 1) sample = null;
        if (sample != null && sample > 1000) throw new IllegalArgumentException("A sample keeps at least every 1000th row.");
        return new Match(List.copyOf(keys), List.copyOf(blocking), List.copyOf(rules), trim(m.dateColumn()), sample);
    }

    private static String rowFilter(String raw) {
        String filter = trim(raw);
        if (filter != null) {
            if (filter.length() > 2000) throw new IllegalArgumentException("A row filter has at most 2000 characters.");
            if (filter.contains(";") || filter.contains("--") || filter.contains("/*")) {
                throw new IllegalArgumentException("A row filter is one SQL condition: no ; and no comments.");
            }
            if (filter.toUpperCase(Locale.ROOT).startsWith("WHERE ")) filter = filter.substring(6).strip();
        }
        return filter;
    }

    private static int frequencyValues(Body b, int defaultFrequencyValues) {
        int values = b.frequencyValues() == null ? defaultFrequencyValues : b.frequencyValues();
        if (values < 5 || values > 1000) throw new IllegalArgumentException("Frequency tables keep from 5 to 1000 values.");
        return values;
    }

    private static Definition columnDefinition(Body b, int defaultFrequencyValues) {
        if (trim(b.table()) == null) throw new IllegalArgumentException("Choose a table.");
        if (b.columns() == null || b.columns().isEmpty()) throw new IllegalArgumentException("Choose at least one column.");
        if (b.columns().size() > 500) throw new IllegalArgumentException("An analysis has at most 500 columns.");
        Set<String> names = new HashSet<>();
        List<ColumnDef> columns = new ArrayList<>();
        for (ColumnDef c : b.columns()) {
            String name = c.name() == null ? "" : c.name();
            if (name.isBlank()) throw new IllegalArgumentException("A column has no name.");
            if (!names.add(name)) throw new IllegalArgumentException("The column " + name + " is chosen twice.");
            Indicators.Kind kind = c.kindValue();
            Set<String> chosen = new LinkedHashSet<>();
            for (String id : c.indicators() == null ? List.<String>of() : c.indicators()) {
                Indicators.Indicator i = Indicators.find(id).filter(x -> x != Indicators.ROW_COUNT)
                        .orElseThrow(() -> new IllegalArgumentException("There is no indicator " + id + "."));
                if (!i.kinds().contains(kind)) {
                    throw new IllegalArgumentException(i.label() + " is not for " + name + " (" + kind.name().toLowerCase(Locale.ROOT) + ").");
                }
                chosen.add(id);
            }
            String def = c.defaultValue() == null || c.defaultValue().isEmpty() ? null : c.defaultValue();
            if (chosen.contains("defaultValueCount") && def == null) {
                throw new IllegalArgumentException("Default value count on " + name + " needs the default value.");
            }
            if (def != null && def.length() > 200) throw new IllegalArgumentException("A default value has at most 200 characters.");
            List<String> patterns = new ArrayList<>(new LinkedHashSet<>(c.patternRefs()));
            if (!patterns.isEmpty() && kind != Indicators.Kind.TEXT) throw new IllegalArgumentException("Patterns are for text columns: " + name + " is not text.");
            if (patterns.size() > 20) throw new IllegalArgumentException("A column has at most 20 patterns.");
            columns.add(new ColumnDef(name, c.type(), c.size(), c.scale(), c.nullable(), kind.name(), def, c.hidden(), List.copyOf(chosen), List.copyOf(patterns)));
        }
        return new Definition(List.copyOf(columns), rowFilter(b.rowFilter()), frequencyValues(b, defaultFrequencyValues));
    }

    static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
