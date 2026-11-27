package org.talaxia.dq.analyses;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;

import org.springframework.stereotype.Service;
import org.talaxia.dq.connections.Connections;
import org.talaxia.dq.connections.Jdbc;
import org.talaxia.dq.connections.Secrets;
import org.talaxia.dq.settings.Settings;

/**
 * The rows behind a figure: the first 100 rows of the source table with a null, a blank, the default value, a duplicated
 * or a unique value, a value (or a pattern, a year, a month ...) of a frequency table, or a value that doesn't match a
 * pattern. Fetched live from the source with the run's analysis version and row filter, never stored.
 */
@Service
public class Drill {
    public static final int ROWS = 100;
    /** For patterns Data Quality checks itself: how many rows it reads at most to find the first non-matching ones. */
    static final int SCAN = 200_000;

    /**
     * What to show. kind: null, blank, default, duplicate, unique, value (with indicator: the frequency table, value or
     * isNull), nomatch (with pattern: its reference). allColumns: every column of the table, else the analysis's.
     */
    public record Request(String column, String kind, String indicator, String value, Boolean isNull, String pattern, Boolean allColumns,
            List<String> parts) {
    }

    public record Rows(String sql, List<String> columns, List<List<String>> rows, boolean more, String note) {
    }

    private final Connections connections;
    private final Secrets secrets;
    private final Jdbc jdbc;
    private final Patterns patterns;
    private final Settings settings;
    private final RunService runService;

    public Drill(Connections connections, Secrets secrets, Jdbc jdbc, Patterns patterns, Settings settings, @org.springframework.context.annotation.Lazy RunService runService) {
        this.runService = runService;
        this.connections = connections;
        this.secrets = secrets;
        this.jdbc = jdbc;
        this.patterns = patterns;
        this.settings = settings;
    }

    public Rows rows(Analyses.Analysis a, Analyses.Definition d, Request r) {
        if (d.redundancy() != null) return redundancy(a, d, r);
        if (d.dependency() != null) return dependency(a, d, r);
        if (d.correlation() != null) return correlation(a, d, r);
        if (d.rules() != null) return failing(a, d, r);
        Analyses.ColumnDef col = d.columns().stream().filter(c -> c.name().equals(r.column())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("The analysis has no column " + r.column() + "."));
        Connections.Stored s = connections.find(a.projectId(), a.connectionId()).orElseThrow(() -> new IllegalStateException("The connection is gone."));
        Jdbc.Target target = new Jdbc.Target(s.url(), s.driver(), s.driverClass(), s.username(), secrets.decrypt(s.passwordEnc()), s.schema());
        Patterns.Pattern pattern = null;
        if ("nomatch".equals(r.kind())) {
            pattern = patterns.find(a.projectId(), r.pattern()).orElseThrow(() -> new IllegalArgumentException("There is no such pattern."));
        }
        Runner.Job job = new Runner.Job(0, target, s.flavour(), a.containerKind(), a.container(), a.table(), d, 1,
                Math.max(1, settings.number("queryTimeoutMinutes")) * 60, pattern == null ? Map.of() : Map.of(pattern.ref(), pattern));
        try (Connection c = jdbc.open(target)) {
            DatabaseMetaData md = c.getMetaData();
            LocalRunner.Sql sql = new LocalRunner.Sql(job, quote(md), md.getDatabaseMajorVersion() + "." + md.getDatabaseMinorVersion());
            String select = Boolean.TRUE.equals(r.allColumns()) ? "*"
                    : String.join(", ", d.columns().stream().map(x -> sql.q(x.name())).toList());
            String q = sql.q(col.name());
            String order = "";
            String condition;
            boolean inDq = false;
            switch (r.kind() == null ? "" : r.kind()) {
                case "null" -> condition = q + " IS NULL";
                case "blank" -> condition = q + " IS NOT NULL AND NOT (" + sql.present(col.name()) + ")";
                case "default" -> {
                    if (col.defaultValue() == null) throw new IllegalArgumentException("The column has no default value.");
                    condition = sql.defaultCondition(col);
                }
                case "duplicate", "unique" -> {
                    String having = "duplicate".equals(r.kind()) ? "> 1" : "= 1";
                    String f = sql.filter();
                    condition = q + " IN (SELECT " + q + " FROM " + sql.table + (f == null ? "" : " WHERE " + f) + " GROUP BY " + q + " HAVING COUNT(*) "
                            + having + ")";
                    order = " ORDER BY " + q;
                }
                case "value" -> {
                    Indicators.Indicator i = Indicators.find(r.indicator() == null ? "frequencyTable" : r.indicator())
                            .filter(x -> x.shape() == Indicators.Shape.FREQUENCY).orElseThrow(() -> new IllegalArgumentException("Not a frequency table."));
                    String e = sql.expr(Indicators.expr(i), col.name());
                    condition = Boolean.TRUE.equals(r.isNull()) || r.value() == null ? e + " IS NULL" : e + " = '" + r.value().replace("'", "''") + "'";
                }
                case "nomatch" -> {
                    if (pattern.kind() == Patterns.Kind.REGEX && !LocalRunner.inDatabase(s.flavour(), sql.version)) {
                        inDq = true;
                        condition = sql.present(col.name());
                    } else {
                        Indicators.Indicator i = pattern.kind() == Patterns.Kind.SQL ? Indicators.SQL_MATCHING : Indicators.REGEX_MATCHING;
                        String t = Indicators.template(i, s.flavour(), sql.version).orElseThrow().sql();
                        String literal = Patterns.literal(Patterns.expression(pattern, s.flavour()).getValue(), s.flavour());
                        String filled = Indicators.fill(t, new Indicators.Fill(sql.table, q, null, null, null, literal));
                        Matcher m = java.util.regex.Pattern.compile("(?is)CASE WHEN (.+?) THEN 1 END").matcher(filled);
                        if (!m.find()) throw new IllegalStateException("The pattern's condition could not be read from its template.");
                        condition = sql.present(col.name()) + " AND NOT (" + m.group(1).strip() + ")";
                    }
                }
                default -> throw new IllegalArgumentException("kind: null, blank, default, duplicate, unique, value or nomatch.");
            }
            String text = "SELECT " + select + " FROM " + sql.table + " WHERE " + sql.where(condition) + order;
            java.util.regex.Pattern regex = inDq ? java.util.regex.Pattern.compile(Patterns.java(pattern)) : null;
            List<List<String>> rows = new ArrayList<>();
            List<String> names = new ArrayList<>();
            boolean more = false;
            String note = null;
            try (Statement st = c.createStatement()) {
                try {
                    st.setQueryTimeout(job.queryTimeoutSeconds());
                } catch (SQLException e) {
                    // the driver has no query timeout
                }
                st.setMaxRows(inDq ? SCAN : ROWS + 1);
                try (ResultSet rs = st.executeQuery(text)) {
                    ResultSetMetaData m = rs.getMetaData();
                    int at = -1;
                    for (int k = 1; k <= m.getColumnCount(); k++) {
                        names.add(m.getColumnLabel(k));
                        if (m.getColumnLabel(k).equalsIgnoreCase(col.name())) at = k;
                    }
                    int read = 0;
                    while (rs.next()) {
                        read++;
                        if (regex != null && Patterns.matches(regex, at > 0 ? rs.getString(at) : null)) continue;
                        if (rows.size() == ROWS) {
                            more = true;
                            break;
                        }
                        List<String> row = new ArrayList<>(names.size());
                        for (int k = 1; k <= names.size(); k++) row.add(LocalRunner.value(rs.getObject(k), null));
                        rows.add(row);
                    }
                    if (regex != null && read >= SCAN && rows.size() < ROWS) note = "Data Quality checked the first " + SCAN + " rows only.";
                }
            }
            if (inDq) text = "-- the rows are checked in Data Quality with the Java expression " + Patterns.java(pattern) + "\n" + text;
            return new Rows(text, names, rows, more, note);
        } catch (SQLException e) {
            throw new Jdbc.SourceError(Jdbc.sqlMessage(e));
        }
    }

    private Jdbc.Target target(long projectId, long connectionId) {
        Connections.Stored s = connections.find(projectId, connectionId).orElseThrow(() -> new IllegalStateException("The connection is gone."));
        return new Jdbc.Target(s.url(), s.driver(), s.driverClass(), s.username(), secrets.decrypt(s.passwordEnc()), s.schema());
    }

    private String flavour(long projectId, long connectionId) {
        return connections.find(projectId, connectionId).map(Connections.Stored::flavour).orElse("SQL");
    }

    /**
     * A redundancy analysis: column ab (A in B) or ba; kind notFound (the rows of X whose key Y doesn't have) or nullKey
     * (the rows of X with a null in the key).
     */
    private Rows redundancy(Analyses.Analysis a, Analyses.Definition d, Request r) {
        Analyses.Redundancy red = d.redundancy();
        boolean ba = "ba".equals(r.column());
        if (!ba && !"ab".equals(r.column())) throw new IllegalArgumentException("column: ab (A in B) or ba (B in A).");
        if (!"notFound".equals(r.kind()) && !"nullKey".equals(r.kind())) throw new IllegalArgumentException("kind: notFound or nullKey.");
        boolean across = red.connectionId() != a.connectionId();
        Jdbc.Target ta = target(a.projectId(), a.connectionId());
        Runner.Job job = new Runner.Job(0, ta, flavour(a.projectId(), a.connectionId()), a.containerKind(), a.container(), a.table(), d, 1,
                Math.max(1, settings.number("queryTimeoutMinutes")) * 60, Map.of(), across ? target(a.projectId(), red.connectionId()) : null,
                across ? flavour(a.projectId(), red.connectionId()) : null);
        List<Connection> open = new ArrayList<>();
        try {
            Connection c = jdbc.open(ta);
            open.add(c);
            DatabaseMetaData md = c.getMetaData();
            LocalRunner.Sql sql = new LocalRunner.Sql(job, quote(md), LocalRunner.version(md));
            Relations.Side[] sides = Relations.sides(job, c, sql, jdbc, open);
            Relations.Side x = ba ? sides[1] : sides[0];
            Relations.Side y = ba ? sides[0] : sides[1];
            if ("nullKey".equals(r.kind())) return select(x.c(), job, "SELECT * FROM " + x.table() + " x WHERE " + x.anyNull("x"), List.of(), null);
            if (!across) return select(x.c(), job, "SELECT * FROM " + x.table() + " x WHERE " + Relations.notFound(x, y), List.of(), null);
            Runner.Stop stop = new Runner.Stop();
            Relations.Keys kx = Relations.keys(x, job, stop);
            Relations.Keys ky = Relations.keys(y, job, stop);
            List<Object[]> missing = new ArrayList<>();
            long more = 0;
            for (Map.Entry<String, Object[]> e : kx.raw().entrySet()) {
                if (ky.counts().containsKey(e.getKey())) continue;
                if (missing.size() < ROWS) missing.add(e.getValue());
                else more++;
            }
            if (missing.isEmpty()) return new Rows(kx.sql(), List.of(), List.of(), false, "Every key of table " + x.name() + " is in table " + y.name() + ".");
            List<String> or = new ArrayList<>();
            List<Object> params = new ArrayList<>();
            for (Object[] key : missing) {
                List<String> and = new ArrayList<>();
                for (int k = 0; k < key.length; k++) {
                    and.add(x.q(x.keys().get(k)) + " = ?");
                    params.add(key[k]);
                }
                or.add("(" + String.join(" AND ", and) + ")");
            }
            String text = "SELECT * FROM " + x.table() + " WHERE " + String.join(" OR ", or);
            Rows rows = select(x.c(), job, text, params, more > 0 ? "The first " + ROWS + " keys of table " + x.name() + " that table " + y.name()
                    + " doesn't have, and their rows." : null);
            return new Rows("-- keys compared in Data Quality (" + kx.sql() + "; " + ky.sql() + ")\n" + text, rows.columns(), rows.rows(),
                    rows.more() || more > 0, rows.note());
        } catch (SQLException e) {
            throw new Jdbc.SourceError(Jdbc.sqlMessage(e));
        } finally {
            for (Connection c : open) {
                try {
                    c.close();
                } catch (SQLException e) {
                    // closed already
                }
            }
        }
    }

    /**
     * A functional dependency analysis: column is the dependency ("A → B"); kind conflict: the rows of one determinant value
     * (value, or isNull), or of every conflict when neither is given.
     */
    private Rows dependency(Analyses.Analysis a, Analyses.Definition d, Request r) {
        if (!"conflict".equals(r.kind())) throw new IllegalArgumentException("kind: conflict.");
        Analyses.Pair p = d.dependency().pairs().stream().filter(x -> x.key().equals(r.column())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("The analysis has no dependency " + r.column() + "."));
        Jdbc.Target ta = target(a.projectId(), a.connectionId());
        Runner.Job job = new Runner.Job(0, ta, flavour(a.projectId(), a.connectionId()), a.containerKind(), a.container(), a.table(), d, 1,
                Math.max(1, settings.number("queryTimeoutMinutes")) * 60, Map.of());
        try (Connection c = jdbc.open(ta)) {
            DatabaseMetaData md = c.getMetaData();
            LocalRunner.Sql sql = new LocalRunner.Sql(job, quote(md), LocalRunner.version(md));
            Relations.DependencySql q = new Relations.DependencySql(sql, p, d.dependency().nulls());
            String condition;
            List<Object> params = new ArrayList<>();
            if (Boolean.TRUE.equals(r.isNull())) {
                condition = q.determinant + " IS NULL";
            } else if (r.value() != null) {
                // a literal, as for frequency table values: the database reads it as the column's type
                condition = q.determinant + " = '" + r.value().replace("'", "''") + "'";
            } else {
                condition = q.determinant + " IN (" + q.conflicting() + ")";
            }
            String text = "SELECT *" + q.from(condition) + " ORDER BY " + q.determinant + ", " + q.dependent;
            return select(c, job, text, params, null);
        } catch (SQLException e) {
            throw new Jdbc.SourceError(Jdbc.sqlMessage(e));
        }
    }

    /** A table analysis: kind failed, column a rule's ref ('' for any rule of the analysis's connection). */
    private Rows failing(Analyses.Analysis a, Analyses.Definition d, Request r) {
        if (!"failed".equals(r.kind())) throw new IllegalArgumentException("kind: failed.");
        RulesRun.Context ctx = runService.context(a.projectId(), a.connectionId(), d.rules());
        Rules.Rule rule = null;
        if (r.column() != null && !r.column().isEmpty()) {
            rule = ctx.rules().stream().filter(x -> x.ref().equals(r.column())).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("The analysis has no rule " + r.column() + "."));
        }
        Jdbc.Target ta = target(a.projectId(), a.connectionId());
        Runner.Job job = new Runner.Job(0, ta, flavour(a.projectId(), a.connectionId()), a.containerKind(), a.container(), a.table(), d, 1,
                Math.max(1, settings.number("queryTimeoutMinutes")) * 60, Map.of(), null, null, Runner.MatchLimits.DEFAULT, ctx);
        try (Connection c = jdbc.open(ta)) {
            DatabaseMetaData md = c.getMetaData();
            LocalRunner.Sql sql = new LocalRunner.Sql(job, quote(md), LocalRunner.version(md));
            return new RulesRun(job, c, sql, jdbc, new Runner.Stop()).failing(rule, ROWS);
        } catch (SQLException e) {
            throw new Jdbc.SourceError(Jdbc.sqlMessage(e));
        }
    }

    /** A correlation: column is the correlation's key, kind group, parts the group's values (null for a null). */
    private Rows correlation(Analyses.Analysis a, Analyses.Definition d, Request r) {
        if (!"group".equals(r.kind())) throw new IllegalArgumentException("kind: group.");
        Analyses.CorrelationItem item = d.correlation().items().stream().filter(x -> x.key().equals(r.column())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("The analysis has no correlation " + r.column() + "."));
        if (r.parts() == null || r.parts().size() != item.groupBy().size()) throw new IllegalArgumentException("parts: one value per group column.");
        Jdbc.Target ta = target(a.projectId(), a.connectionId());
        Runner.Job job = new Runner.Job(0, ta, flavour(a.projectId(), a.connectionId()), a.containerKind(), a.container(), a.table(), d, 1,
                Math.max(1, settings.number("queryTimeoutMinutes")) * 60, Map.of());
        try (Connection c = jdbc.open(ta)) {
            DatabaseMetaData md = c.getMetaData();
            LocalRunner.Sql sql = new LocalRunner.Sql(job, quote(md), LocalRunner.version(md));
            List<String> and = new ArrayList<>();
            for (int k = 0; k < item.groupBy().size(); k++) {
                String v = r.parts().get(k);
                // a literal, as for frequency table values: the database reads it as the column's type
                and.add(sql.q(item.groupBy().get(k)) + (v == null ? " IS NULL" : " = '" + v.replace("'", "''") + "'"));
            }
            String w = sql.where(String.join(" AND ", and));
            String text = "SELECT * FROM " + sql.table + " WHERE " + w + (item.measure() == null ? "" : " ORDER BY " + sql.q(item.measure()));
            return select(c, job, text, List.of(), null);
        } catch (SQLException e) {
            throw new Jdbc.SourceError(Jdbc.sqlMessage(e));
        }
    }

    /** The first rows of a query (with its parameters, as text). */
    private static Rows select(Connection c, Runner.Job job, String text, List<Object> params, String note) throws SQLException {
        List<List<String>> rows = new ArrayList<>();
        List<String> names = new ArrayList<>();
        boolean more = false;
        try (java.sql.PreparedStatement st = c.prepareStatement(text)) {
            try {
                st.setQueryTimeout(job.queryTimeoutSeconds());
            } catch (SQLException e) {
                // the driver has no query timeout
            }
            st.setMaxRows(ROWS + 1);
            for (int k = 0; k < params.size(); k++) st.setObject(k + 1, params.get(k));
            try (ResultSet rs = st.executeQuery()) {
                ResultSetMetaData m = rs.getMetaData();
                for (int k = 1; k <= m.getColumnCount(); k++) names.add(m.getColumnLabel(k));
                while (rs.next()) {
                    if (rows.size() == ROWS) {
                        more = true;
                        break;
                    }
                    List<String> row = new ArrayList<>(names.size());
                    for (int k = 1; k <= names.size(); k++) row.add(LocalRunner.value(rs.getObject(k), null));
                    rows.add(row);
                }
            }
        }
        return new Rows(text, names, rows, more, note);
    }

    private static String quote(DatabaseMetaData md) {
        try {
            String q = md.getIdentifierQuoteString();
            return q == null || q.isBlank() ? "" : q.strip();
        } catch (SQLException e) {
            return "\"";
        }
    }
}
