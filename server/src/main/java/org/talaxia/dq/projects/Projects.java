package org.talaxia.dq.projects;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.talaxia.dq.Times;

/** Data Quality's own projects (not linked to studio or Ops Center projects) and who works in them. */
@Service
public class Projects {

    /** STEWARD: Data Steward; VIEWER: sees results only. */
    public enum Role {
        STEWARD, VIEWER
    }

    public record Project(long id, String name, String description, boolean archived, String createdAt, String createdBy) {
    }

    public record Member(long userId, String username, String displayName, boolean enabled, Role role, String addedAt, String addedBy) {
    }

    static final RowMapper<Project> ROW = (rs, n) -> new Project(rs.getLong("id"), rs.getString("name"), rs.getString("description"),
            rs.getInt("archived") == 1, rs.getString("created_at"), rs.getString("created_by"));

    private final JdbcClient db;

    public Projects(JdbcClient db) {
        this.db = db;
    }

    public Optional<Project> find(long id) {
        return db.sql("SELECT * FROM projects WHERE id = ?").param(id).query(ROW).optional();
    }

    public List<Project> all() {
        return db.sql("SELECT * FROM projects ORDER BY archived, name COLLATE NOCASE").query(ROW).list();
    }

    /** The projects a user is a member of, not archived. */
    public List<Project> of(long userId) {
        return db.sql("""
                SELECT p.* FROM projects p JOIN project_members m ON m.project_id = p.id
                WHERE m.user_id = ? AND p.archived = 0 ORDER BY p.name COLLATE NOCASE""").param(userId).query(ROW).list();
    }

    public Optional<Role> role(long projectId, long userId) {
        return db.sql("SELECT role FROM project_members WHERE project_id = ? AND user_id = ?").params(projectId, userId)
                .query(String.class).optional().map(Role::valueOf);
    }

    public Project create(String name, String description, String by) {
        String n = name(name);
        if (db.sql("SELECT count(*) FROM projects WHERE name = ?").param(n).query(Long.class).single() > 0) {
            throw new IllegalStateException("There is already a project " + n + ".");
        }
        db.sql("INSERT INTO projects (name, description, created_at, created_by) VALUES (?, ?, ?, ?)")
                .params(n, blankToNull(description), Times.now(), by).update();
        return db.sql("SELECT * FROM projects WHERE name = ?").param(n).query(ROW).single();
    }

    public void update(long id, String name, String description, boolean archived) {
        String n = name(name);
        if (db.sql("SELECT count(*) FROM projects WHERE name = ? AND id <> ?").params(n, id).query(Long.class).single() > 0) {
            throw new IllegalStateException("There is already a project " + n + ".");
        }
        db.sql("UPDATE projects SET name = ?, description = ?, archived = ? WHERE id = ?").params(n, blankToNull(description), archived ? 1 : 0, id).update();
    }

    public List<Member> members(long projectId) {
        return db.sql("""
                SELECT u.id, u.username, u.display_name, u.enabled, m.role, m.added_at, m.added_by
                FROM project_members m JOIN users u ON u.id = m.user_id WHERE m.project_id = ?
                ORDER BY CASE m.role WHEN 'STEWARD' THEN 0 ELSE 1 END, u.display_name COLLATE NOCASE""").param(projectId)
                .query((rs, n) -> new Member(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getInt(4) == 1, Role.valueOf(rs.getString(5)),
                        rs.getString(6), rs.getString(7))).list();
    }

    /** Adds the user or changes their role; true when they were not a member yet. */
    public boolean setMember(long projectId, long userId, Role role, String by) {
        boolean added = role(projectId, userId).isEmpty();
        db.sql("""
                INSERT INTO project_members (project_id, user_id, role, added_at, added_by) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (project_id, user_id) DO UPDATE SET role = excluded.role""")
                .params(projectId, userId, role.name(), Times.now(), by).update();
        return added;
    }

    public boolean removeMember(long projectId, long userId) {
        return db.sql("DELETE FROM project_members WHERE project_id = ? AND user_id = ?").params(projectId, userId).update() > 0;
    }

    public record Counts(long members, long stewards, long connections) {
    }

    public Counts counts(long projectId) {
        return db.sql("""
                SELECT (SELECT count(*) FROM project_members WHERE project_id = :p),
                       (SELECT count(*) FROM project_members WHERE project_id = :p AND role = 'STEWARD'),
                       (SELECT count(*) FROM connections WHERE project_id = :p)""").param("p", projectId)
                .query((rs, n) -> new Counts(rs.getLong(1), rs.getLong(2), rs.getLong(3))).single();
    }

    static String name(String name) {
        String n = name == null ? "" : name.trim();
        if (n.isEmpty()) throw new IllegalArgumentException("A project needs a name.");
        if (n.length() > 80) throw new IllegalArgumentException("A project name has at most 80 characters.");
        return n;
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
