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
    public record Request(String column, String kind, String indicator, String value, Boolean isNull, String pattern, Boolean allColumns) {
    }

    public record Rows(String sql, List<String> columns, List<List<String>> rows, boolean more, String note) {
    }

    private final Connections connections;
    private final Secrets secrets;
    private final Jdbc jdbc;
    private final Patterns patterns;
    private final Settings settings;

    public Drill(Connections connections, Secrets secrets, Jdbc jdbc, Patterns patterns, Settings settings) {
        this.connections = connections;
        this.secrets = secrets;
        this.jdbc = jdbc;
        this.patterns = patterns;
        this.settings = settings;
    }

    public Rows rows(Analyses.Analysis a, Analyses.Definition d, Request r) {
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

    private static String quote(DatabaseMetaData md) {
        try {
            String q = md.getIdentifierQuoteString();
            return q == null || q.isBlank() ? "" : q.strip();
        } catch (SQLException e) {
            return "\"";
        }
    }
}
