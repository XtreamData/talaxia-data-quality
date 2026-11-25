package org.talaxia.dq.connections;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.Driver;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.stereotype.Service;

import jakarta.annotation.PreDestroy;

/**
 * Talking to a source database: opening a read-only connection with the connection's driver, the test, and browsing
 * schemas, tables and columns. Every call has a time limit, so a database that does not answer never holds a request.
 * In stage 1 this runs in the Data Quality server; the runner (DQ 0.2.0) keeps it behind an interface so DQ-only Job
 * Engines can take it over.
 */
@Service
public class Jdbc {
    static final int SECONDS = 30;
    private static final Set<String> WRITES = Set.of("INSERT", "UPDATE", "DELETE", "ALL", "ALL PRIVILEGES", "TRUNCATE");

    /** What is needed to reach a database. */
    public record Target(String url, String driver, String driverClass, String username, String password, String schema) {
    }

    /**
     * The test's result. canWrite: true when the user may change tables of the schema (a warning: profiling only reads),
     * false when it may not, null when the database does not say.
     */
    public record TestResult(boolean ok, String message, String product, String productVersion, String driverName, String driverVersion,
            long millis, Boolean canWrite) {
    }

    /** Schemas, or catalogs for databases that have no schemas (MySQL, MariaDB). */
    public record Containers(String kind, List<String> names, String current) {
    }

    public record Table(String name, String type, String remarks) {
    }

    /**
     * A column. kind: what its JDBC type holds (TEXT, NUMBER, DATE, OTHER), which picks its indicators; defaultValue: its
     * default when the database gives a plain value (not a function such as a sequence or the current time).
     */
    public record Column(String name, String type, int size, int scale, boolean nullable, String remarks, int jdbcType, String kind,
            String defaultValue, boolean primaryKey) {
    }

    /** The source database (or its driver) failed: 502, with the database's own words. */
    public static class SourceError extends RuntimeException {
        public SourceError(String message) {
            super(message);
        }
    }

    private interface Work<T> {
        T run(Connection c) throws SQLException;
    }

    private final DriverStore drivers;
    private final ExecutorService pool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "jdbc");
        t.setDaemon(true);
        return t;
    });

    public Jdbc(DriverStore drivers) {
        this.drivers = drivers;
    }

    @PreDestroy
    void stop() {
        pool.shutdownNow();
    }

    public TestResult test(Target t) {
        long start = System.nanoTime();
        try {
            return with(t, c -> {
                DatabaseMetaData md = c.getMetaData();
                Boolean canWrite = canWrite(md, c, t);
                long ms = (System.nanoTime() - start) / 1_000_000;
                String message = Boolean.TRUE.equals(canWrite)
                        ? "Connected. This user can change tables: profiling only reads, so a read-only user is safer."
                        : "Connected.";
                return new TestResult(true, message, md.getDatabaseProductName(), md.getDatabaseProductVersion(), md.getDriverName(),
                        md.getDriverVersion(), ms, canWrite);
            });
        } catch (RuntimeException e) {
            return new TestResult(false, e.getMessage(), null, null, null, null, (System.nanoTime() - start) / 1_000_000, null);
        }
    }

    public Containers containers(Target t) {
        return with(t, c -> {
            DatabaseMetaData md = c.getMetaData();
            List<String> schemas = new ArrayList<>();
            try (ResultSet rs = md.getSchemas()) {
                while (rs.next()) schemas.add(rs.getString("TABLE_SCHEM"));
            }
            if (!schemas.isEmpty()) {
                String current = t.schema() != null && !t.schema().isBlank() ? t.schema() : currentSchema(c);
                return new Containers("schema", schemas, current);
            }
            List<String> catalogs = new ArrayList<>();
            try (ResultSet rs = md.getCatalogs()) {
                while (rs.next()) catalogs.add(rs.getString("TABLE_CAT"));
            }
            return new Containers("catalog", catalogs, c.getCatalog());
        });
    }

    public List<Table> tables(Target t, String kind, String container) {
        return with(t, c -> {
            List<Table> out = new ArrayList<>();
            boolean catalog = "catalog".equals(kind);
            try (ResultSet rs = c.getMetaData().getTables(catalog ? container : null, catalog ? null : container, "%", new String[] {"TABLE", "VIEW"})) {
                while (rs.next() && out.size() < 5000) out.add(new Table(rs.getString("TABLE_NAME"), rs.getString("TABLE_TYPE"), rs.getString("REMARKS")));
            }
            out.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
            return out;
        });
    }

    public List<Column> columns(Target t, String kind, String container, String table) {
        return with(t, c -> {
            List<Column> out = new ArrayList<>();
            boolean catalog = "catalog".equals(kind);
            java.util.Set<String> keys = new java.util.HashSet<>();
            try (ResultSet pk = c.getMetaData().getPrimaryKeys(catalog ? container : null, catalog ? null : container, table)) {
                while (pk.next()) keys.add(pk.getString("COLUMN_NAME"));
            } catch (SQLException e) {
                // a driver without primary keys: none marked
            }
            try (ResultSet rs = c.getMetaData().getColumns(catalog ? container : null, catalog ? null : container, table, "%")) {
                while (rs.next()) {
                    int jdbcType = rs.getInt("DATA_TYPE");
                    String def;
                    try {
                        def = literal(rs.getString("COLUMN_DEF"));
                    } catch (SQLException e) {
                        def = null;
                    }
                    out.add(new Column(rs.getString("COLUMN_NAME"), rs.getString("TYPE_NAME"), rs.getInt("COLUMN_SIZE"), rs.getInt("DECIMAL_DIGITS"),
                            rs.getInt("NULLABLE") != DatabaseMetaData.columnNoNulls, rs.getString("REMARKS"), jdbcType,
                            org.talaxia.dq.analyses.Indicators.Kind.of(jdbcType).name(), def, keys.contains(rs.getString("COLUMN_NAME"))));
                }
            }
            return out;
        });
    }

    /**
     * A column default as a plain value: 0, 'active', 'active'::character varying, N'x' give 0, active, active, x; a
     * function (nextval(...), CURRENT_TIMESTAMP, now()) gives null.
     */
    static String literal(String def) {
        if (def == null) return null;
        String d = def.strip();
        int cast = d.lastIndexOf("::");
        if (cast > 0 && d.startsWith("'")) d = d.substring(0, cast);
        if (d.startsWith("(") && d.endsWith(")")) d = d.substring(1, d.length() - 1).strip();
        if (d.startsWith("N'")) d = d.substring(1);
        if (d.length() >= 2 && d.startsWith("'") && d.endsWith("'")) return d.substring(1, d.length() - 1).replace("''", "'");
        if (d.matches("-?\\d+(\\.\\d+)?")) return d;
        // MySQL gives text defaults without quotes; a function has brackets or is a keyword
        if (d.isEmpty() || d.contains("(") || d.equalsIgnoreCase("NULL") || d.toUpperCase(Locale.ROOT).startsWith("CURRENT_")) return null;
        return d;
    }

    /**
     * A read-only connection for the runner, which closes it; opening is limited to SECONDS seconds. Statements set
     * their own time limits.
     */
    public Connection open(Target t) {
        return with0(t);
    }

    private Connection with0(Target t) {
        Future<Connection> f = pool.submit(() -> {
            Driver d = drivers.driver(t.driver(), t.driverClass());
            Properties p = new Properties();
            if (t.username() != null && !t.username().isBlank()) p.setProperty("user", t.username());
            if (t.password() != null) p.setProperty("password", t.password());
            Connection c = d.connect(t.url(), p);
            if (c == null) throw new IllegalArgumentException("The driver " + t.driver() + " does not take this URL: " + t.url());
            try {
                c.setReadOnly(true);
            } catch (SQLException e) {
                // drivers that cannot say so still only get SELECTs
            }
            return c;
        });
        try {
            return f.get(SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new SourceError("The database gave no answer within " + SECONDS + " seconds.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SourceError("Stopped.");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SQLException s) throw new SourceError(sqlMessage(s));
            if (cause instanceof RuntimeException r && r.getMessage() != null) throw new SourceError(r.getMessage());
            throw new SourceError(String.valueOf(cause));
        }
    }

    /** Opens the connection read-only, does the work, closes it; at most SECONDS seconds. */
    private <T> T with(Target t, Work<T> work) {
        Future<T> f = pool.submit(() -> {
            Driver d = drivers.driver(t.driver(), t.driverClass());
            Properties p = new Properties();
            if (t.username() != null && !t.username().isBlank()) p.setProperty("user", t.username());
            if (t.password() != null) p.setProperty("password", t.password());
            Connection c = d.connect(t.url(), p);
            if (c == null) throw new IllegalArgumentException("The driver " + t.driver() + " does not take this URL: " + t.url());
            try (c) {
                try {
                    c.setReadOnly(true);
                } catch (SQLException e) {
                    // drivers that cannot say so still only get SELECTs
                }
                return work.run(c);
            }
        });
        try {
            return f.get(SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            throw new SourceError("The database gave no answer within " + SECONDS + " seconds.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SourceError("Stopped.");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof SQLException s) throw new SourceError(sqlMessage(s));
            if (cause instanceof RuntimeException r && r.getMessage() != null) throw new SourceError(r.getMessage());
            throw new SourceError(String.valueOf(cause));
        }
    }

    public static String sqlMessage(SQLException e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage().strip();
        return e.getSQLState() == null || e.getSQLState().isBlank() ? m : m + " (SQL state " + e.getSQLState() + ")";
    }

    private static String currentSchema(Connection c) {
        try {
            return c.getSchema();
        } catch (SQLException | AbstractMethodError e) {
            return null;
        }
    }

    /** From the table privileges the database reports for the user (or PUBLIC) in the schema; null when it reports none. */
    private static Boolean canWrite(DatabaseMetaData md, Connection c, Target t) {
        String user;
        try {
            user = md.getUserName();
        } catch (SQLException e) {
            return null;
        }
        String schema = t.schema() != null && !t.schema().isBlank() ? t.schema() : currentSchema(c);
        boolean seen = false;
        try (ResultSet rs = md.getTablePrivileges(null, schema, "%")) {
            int n = 0;
            while (rs.next() && n++ < 2000) {
                seen = true;
                String grantee = rs.getString("GRANTEE");
                String privilege = rs.getString("PRIVILEGE");
                if (grantee == null || privilege == null) continue;
                boolean mine = grantee.equalsIgnoreCase("PUBLIC") || (user != null && (grantee.equalsIgnoreCase(user)
                        || grantee.toUpperCase(Locale.ROOT).startsWith("'" + user.toUpperCase(Locale.ROOT) + "'")));
                if (mine && WRITES.contains(privilege.toUpperCase(Locale.ROOT))) return true;
            }
        } catch (SQLException | RuntimeException e) {
            return null;
        }
        return seen ? Boolean.FALSE : null;
    }
}
