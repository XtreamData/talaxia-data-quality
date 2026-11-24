package org.talaxia.dq.connections;

import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.talaxia.dq.Times;

/**
 * A project's connections, kept in Data Quality only. KNOWN: a database of the list, its URL made from host, port and
 * database, its driver and flavour set; JDBC: a URL, a driver (Maven coordinate), its class and a SQL flavour.
 */
@Service
public class Connections {

    public enum Form {
        KNOWN, JDBC
    }

    /** As it is stored, the password encrypted. */
    public record Stored(long id, long projectId, String name, Form form, String databaseType, String host, Integer port, String database,
            String schema, String url, String driver, String driverClass, String flavour, String username, String passwordEnc, String label,
            String createdAt, String createdBy, String updatedAt, String updatedBy, String testedAt, Boolean testOk, String testMessage) {
    }

    /** What a Data Steward sends; for a change, password null keeps the stored one and "" removes it. */
    public record Body(String name, Form form, String databaseType, String host, Integer port, String database, String schema, String url,
            String driver, String driverClass, String flavour, String username, String password, String label) {
    }

    /** The values checked and completed: the URL made, a known database's driver and flavour set. */
    public record Clean(String name, Form form, String databaseType, String host, Integer port, String database, String schema, String url,
            String driver, String driverClass, String flavour, String username, String label) {
    }

    static final RowMapper<Stored> ROW = (rs, n) -> new Stored(rs.getLong("id"), rs.getLong("project_id"), rs.getString("name"),
            Form.valueOf(rs.getString("form")), rs.getString("database_type"), rs.getString("host"),
            rs.getObject("port") == null ? null : rs.getInt("port"), rs.getString("database_name"), rs.getString("schema_name"), rs.getString("url"),
            rs.getString("driver"), rs.getString("driver_class"), rs.getString("flavour"), rs.getString("username"), rs.getString("password_enc"),
            rs.getString("label"), rs.getString("created_at"), rs.getString("created_by"), rs.getString("updated_at"), rs.getString("updated_by"),
            rs.getString("tested_at"), rs.getObject("test_ok") == null ? null : rs.getInt("test_ok") == 1, rs.getString("test_message"));

    private final JdbcClient db;

    public Connections(JdbcClient db) {
        this.db = db;
    }

    public List<Stored> of(long projectId) {
        return db.sql("SELECT * FROM connections WHERE project_id = ? ORDER BY name COLLATE NOCASE").param(projectId).query(ROW).list();
    }

    public Optional<Stored> find(long projectId, long id) {
        return db.sql("SELECT * FROM connections WHERE project_id = ? AND id = ?").params(projectId, id).query(ROW).optional();
    }

    public Stored create(long projectId, Clean c, String passwordEnc, String by) {
        taken(projectId, c.name(), -1);
        String now = Times.now();
        db.sql("""
                INSERT INTO connections (project_id, name, form, database_type, host, port, database_name, schema_name, url, driver, driver_class,
                    flavour, username, password_enc, label, created_at, created_by, updated_at, updated_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(projectId, c.name(), c.form().name(), c.databaseType(), c.host(), c.port(), c.database(), c.schema(), c.url(), c.driver(),
                        c.driverClass(), c.flavour(), c.username(), passwordEnc, c.label(), now, by, now, by)
                .update();
        long id = db.sql("SELECT id FROM connections WHERE project_id = ? AND name = ?").params(projectId, c.name()).query(Long.class).single();
        return find(projectId, id).orElseThrow();
    }

    public Stored update(long projectId, long id, Clean c, String passwordEnc, String by) {
        taken(projectId, c.name(), id);
        db.sql("""
                UPDATE connections SET name = ?, form = ?, database_type = ?, host = ?, port = ?, database_name = ?, schema_name = ?, url = ?,
                    driver = ?, driver_class = ?, flavour = ?, username = ?, password_enc = ?, label = ?, updated_at = ?, updated_by = ?
                WHERE project_id = ? AND id = ?""")
                .params(c.name(), c.form().name(), c.databaseType(), c.host(), c.port(), c.database(), c.schema(), c.url(), c.driver(), c.driverClass(),
                        c.flavour(), c.username(), passwordEnc, c.label(), Times.now(), by, projectId, id)
                .update();
        return find(projectId, id).orElseThrow();
    }

    public boolean delete(long projectId, long id) {
        return db.sql("DELETE FROM connections WHERE project_id = ? AND id = ?").params(projectId, id).update() > 0;
    }

    public void tested(long id, boolean ok, String message) {
        db.sql("UPDATE connections SET tested_at = ?, test_ok = ?, test_message = ? WHERE id = ?").params(Times.now(), ok ? 1 : 0, message, id).update();
    }

    private void taken(long projectId, String name, long except) {
        if (db.sql("SELECT count(*) FROM connections WHERE project_id = ? AND name = ? AND id <> ?").params(projectId, name, except)
                .query(Long.class).single() > 0) {
            throw new IllegalStateException("The project already has a connection " + name + ".");
        }
    }

    /** Checks a Data Steward's values and completes them. */
    public static Clean clean(Body b) {
        String name = trim(b.name());
        if (name == null) throw new IllegalArgumentException("A connection needs a name.");
        if (name.length() > 80) throw new IllegalArgumentException("A connection name has at most 80 characters.");
        if (b.form() == null) throw new IllegalArgumentException("Choose Known database or Generic JDBC.");
        String label = trim(b.label());
        if (label != null && label.length() > 20) throw new IllegalArgumentException("A label has at most 20 characters.");
        String username = trim(b.username());
        String schema = trim(b.schema());
        if (b.form() == Form.KNOWN) {
            Catalog.Database d = Catalog.database(b.databaseType()).orElseThrow(() -> new IllegalArgumentException("Choose a database."));
            String host = trim(b.host());
            if (host == null) throw new IllegalArgumentException("Enter the database's host.");
            if (!host.matches("[A-Za-z0-9._:\\[\\]-]+")) throw new IllegalArgumentException("A host is a name or an IP address.");
            int port = b.port() == null ? d.port() : b.port();
            if (port < 1 || port > 65535) throw new IllegalArgumentException("A port is a number from 1 to 65535.");
            String database = trim(b.database());
            if (database == null) throw new IllegalArgumentException("Enter the " + d.databaseLabel().toLowerCase() + ".");
            if (database.matches(".*[;/?&\\s].*")) throw new IllegalArgumentException("The " + d.databaseLabel().toLowerCase() + " cannot hold ; / ? & or spaces.");
            return new Clean(name, Form.KNOWN, d.id(), host, port, database, schema, d.url(host, port, database), d.driver(), d.driverClass(),
                    d.flavour(), username, label);
        }
        String url = trim(b.url());
        if (url == null || !url.startsWith("jdbc:")) throw new IllegalArgumentException("A JDBC URL starts with jdbc:");
        if (url.matches(".*<[A-Za-z][A-Za-z :]*>.*")) throw new IllegalArgumentException("Fill in the parts of the URL in angle brackets, such as <host>.");
        String driver = trim(b.driver());
        DriverStore.check(driver);
        String cls = trim(b.driverClass());
        if (cls == null || !cls.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+")) {
            throw new IllegalArgumentException("Enter the driver's class, such as org.postgresql.Driver.");
        }
        Catalog.Flavour f = Catalog.flavour(b.flavour()).orElseThrow(() -> new IllegalArgumentException("Choose the SQL flavour."));
        return new Clean(name, Form.JDBC, null, null, null, null, schema, url, driver, cls, f.id(), username, label);
    }

    static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
