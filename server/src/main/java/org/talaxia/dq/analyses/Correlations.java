package org.talaxia.dq.analyses;

import java.math.BigDecimal;
import java.math.MathContext;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The run of a correlation analysis (0.6.0), as tdq-studio-se's column set correlations: one GROUP BY per correlation.
 *
 * <ul>
 * <li>NOMINAL (Multiple Column Correlation): the combinations of the columns and their rows, most frequent first; for
 * two columns also a grid of the 10 most frequent values of each.</li>
 * <li>NUMERIC (Averaged Multiple Column Frequency Table): per group its rows, and the count, minimum, average and maximum
 * of the number.</li>
 * <li>DATE (Min Max Date Multiple Column Frequency Table): per group its rows, and its first and last date.</li>
 * </ul>
 *
 * Figures (column: the correlation's key, "country × amount"): {@code corr:rows}, {@code corr:groups} (distinct groups),
 * {@code corr:top} (how many kept); NUMERIC {@code corr:measured}, {@code corr:min}, {@code corr:avg}, {@code corr:max}; DATE
 * {@code corr:measured}, {@code corr:first}, {@code corr:last}. Values {@code corr:top}: the groups kept (the analysis's
 * "Groups kept"), each with its parts and statistics in extra; {@code corr:grid}: the grid of a two-column nominal
 * correlation. No score: a correlation describes.
 */
final class Correlations {
    static final int GRID = 10;

    private final Runner.Job job;
    private final Runner.Listener listener;
    private final Runner.Stop stop;
    private final Connection c;
    private final LocalRunner.Sql sql;

    Correlations(Runner.Job job, Runner.Listener listener, Runner.Stop stop, Connection c, LocalRunner.Sql sql) {
        this.job = job;
        this.listener = listener;
        this.stop = stop;
        this.c = c;
        this.sql = sql;
    }

    void run(String product) {
        List<Analyses.CorrelationItem> items = job.definition().correlation().items();
        int queries = 1;
        for (Analyses.CorrelationItem i : items) queries += 3 + ("NOMINAL".equals(i.kind()) && i.groupBy().size() == 2 && !i.hidden() ? 3 : 0);
        listener.started(product, queries);
        String count = "SELECT COUNT(*)" + from(null);
        Object[] total = one("", "rowCount", count);
        if (total != null) listener.rowCount(number(total[0]).longValue());
        for (Analyses.CorrelationItem i : items) {
            if (stop.stopped()) return;
            item(i);
        }
    }

    private String from(String condition) {
        String w = sql.where(condition);
        return " FROM " + sql.table + (w == null ? "" : " WHERE " + w);
    }

    private String groups(Analyses.CorrelationItem i) {
        return String.join(", ", i.groupBy().stream().map(sql::q).toList());
    }

    private void item(Analyses.CorrelationItem i) {
        String key = i.key();
        String g = groups(i);
        String m = i.measure() == null ? null : sql.q(i.measure());
        one(key, "corr:groups", "SELECT COUNT(*) FROM (SELECT DISTINCT " + g + from(null) + ") d");
        String stats = switch (i.kind()) {
            case "NUMERIC" -> ", COUNT(" + m + "), MIN(" + m + "), SUM(" + m + "), MAX(" + m + ")";
            case "DATE" -> ", COUNT(" + m + "), MIN(" + m + "), MAX(" + m + ")";
            default -> "";
        };
        // the whole table first: what each group is compared with
        Object[] all = one(null, null, "SELECT COUNT(*)" + stats + from(null));
        if (all != null) {
            String text = "SELECT COUNT(*)" + stats + from(null);
            result(key, "corr:rows", number(all[0]).toString(), text);
            if (!"NOMINAL".equals(i.kind())) {
                result(key, "corr:measured", number(all[1]).toString(), text);
                if ("NUMERIC".equals(i.kind())) {
                    result(key, "corr:min", LocalRunner.value(all[2], null), text);
                    result(key, "corr:avg", avg(all[3], all[1]), text);
                    result(key, "corr:max", LocalRunner.value(all[4], null), text);
                } else {
                    result(key, "corr:first", LocalRunner.value(all[2], null), text);
                    result(key, "corr:last", LocalRunner.value(all[3], null), text);
                }
            }
        } else {
            listener.result(new Runs.Result(key, "corr:rows", null, false, lastError, "SELECT COUNT(*)" + stats + from(null), 0L), null);
        }
        if (stop.stopped()) return;
        top(i, key, g, stats);
        if ("NOMINAL".equals(i.kind()) && i.groupBy().size() == 2 && !i.hidden() && !stop.stopped()) grid(i, key);
    }

    private void top(Analyses.CorrelationItem i, String key, String g, String stats) {
        String text = "SELECT " + g + ", COUNT(*)" + stats + from(null) + " GROUP BY " + g + " ORDER BY COUNT(*) DESC";
        int n = i.groupBy().size();
        int kept = job.definition().frequencyValues();
        long start = System.nanoTime();
        try {
            List<Runs.Value> values = new ArrayList<>();
            Statement s = LocalRunner.statement(c, job, stop);
            try (s) {
                s.setMaxRows(kept);
                try (ResultSet rs = s.executeQuery(text)) {
                    while (rs.next() && values.size() < kept) {
                        List<String> parts = new ArrayList<>();
                        for (int k = 1; k <= n; k++) parts.add(LocalRunner.value(rs.getObject(k), null));
                        long rows = rs.getLong(n + 1);
                        Map<String, Object> extra = new LinkedHashMap<>();
                        if (!i.hidden()) extra.put("parts", parts);
                        if ("NUMERIC".equals(i.kind())) {
                            extra.put("measured", rs.getLong(n + 2));
                            extra.put("min", LocalRunner.value(rs.getObject(n + 3), null));
                            extra.put("avg", avg(rs.getObject(n + 4), rs.getObject(n + 2)));
                            extra.put("max", LocalRunner.value(rs.getObject(n + 5), null));
                        } else if ("DATE".equals(i.kind())) {
                            extra.put("measured", rs.getLong(n + 2));
                            extra.put("first", LocalRunner.value(rs.getObject(n + 3), null));
                            extra.put("last", LocalRunner.value(rs.getObject(n + 4), null));
                        }
                        boolean allNull = parts.stream().allMatch(java.util.Objects::isNull);
                        String label = i.hidden() ? null : String.join(" · ", parts.stream().map(p -> p == null ? "(null)" : p).toList());
                        values.add(new Runs.Value(label, allNull && !i.hidden(), i.hidden(), rows, extra));
                    }
                }
            } finally {
                stop.remove(s);
            }
            listener.result(new Runs.Result(key, "corr:top", String.valueOf(values.size()), true, null, text, ms(start)), values);
            listener.progress(true);
        } catch (SQLException | RuntimeException e) {
            listener.result(new Runs.Result(key, "corr:top", null, false, Relations.message(e), text, ms(start)), null);
            listener.progress(false);
        }
    }

    /** Two columns: the 10 most frequent values of each (nulls left out), and the rows of each pair of them. */
    private void grid(Analyses.CorrelationItem i, String key) {
        String a = sql.q(i.groupBy().get(0));
        String b = sql.q(i.groupBy().get(1));
        long start = System.nanoTime();
        String text = null;
        try {
            List<Object[]> ra = list("SELECT " + a + ", COUNT(*)" + from(a + " IS NOT NULL") + " GROUP BY " + a + " ORDER BY COUNT(*) DESC", GRID);
            List<Object[]> rb = list("SELECT " + b + ", COUNT(*)" + from(b + " IS NOT NULL") + " GROUP BY " + b + " ORDER BY COUNT(*) DESC", GRID);
            List<String> rows = ra.stream().map(r -> LocalRunner.value(r[0], null)).toList();
            List<String> cols = rb.stream().map(r -> LocalRunner.value(r[0], null)).toList();
            long[][] cells = new long[rows.size()][cols.size()];
            if (!rows.isEmpty() && !cols.isEmpty()) {
                text = "SELECT " + a + ", " + b + ", COUNT(*)" + from(a + " IN (" + literals(rows) + ") AND " + b + " IN (" + literals(cols) + ")")
                        + " GROUP BY " + a + ", " + b;
                for (Object[] r : list(text, GRID * GRID)) {
                    int x = rows.indexOf(LocalRunner.value(r[0], null));
                    int y = cols.indexOf(LocalRunner.value(r[1], null));
                    if (x >= 0 && y >= 0) cells[x][y] += number(r[2]).longValue();
                }
            }
            List<List<Long>> matrix = new ArrayList<>();
            long sum = 0;
            for (long[] row : cells) {
                List<Long> l = new ArrayList<>();
                for (long v : row) {
                    l.add(v);
                    sum += v;
                }
                matrix.add(l);
            }
            Map<String, Object> extra = new LinkedHashMap<>();
            extra.put("rows", rows);
            extra.put("cols", cols);
            extra.put("rowTotals", ra.stream().map(r -> number(r[1]).longValue()).toList());
            extra.put("colTotals", rb.stream().map(r -> number(r[1]).longValue()).toList());
            extra.put("cells", matrix);
            listener.result(new Runs.Result(key, "corr:grid", String.valueOf(sum), true, null, text, ms(start)),
                    List.of(new Runs.Value("grid", false, false, sum, extra)));
            listener.progress(true);
            listener.progress(true);
            listener.progress(true);
        } catch (SQLException | RuntimeException e) {
            listener.result(new Runs.Result(key, "corr:grid", null, false, Relations.message(e), text, ms(start)), null);
            listener.progress(false);
        }
    }

    private static String literals(List<String> values) {
        return String.join(", ", values.stream().map(v -> "'" + v.replace("'", "''") + "'").toList());
    }

    private List<Object[]> list(String text, int max) throws SQLException {
        Statement s = LocalRunner.statement(c, job, stop);
        try (s) {
            s.setMaxRows(max);
            List<Object[]> out = new ArrayList<>();
            try (ResultSet rs = s.executeQuery(text)) {
                int n = rs.getMetaData().getColumnCount();
                while (rs.next() && out.size() < max) {
                    Object[] row = new Object[n];
                    for (int k = 0; k < n; k++) row[k] = rs.getObject(k + 1);
                    out.add(row);
                }
            }
            return out;
        } finally {
            stop.remove(s);
        }
    }

    private String lastError;

    /** One row of a query; a figure (key and id) for its first value when an id is given. Null when it failed. */
    private Object[] one(String key, String id, String text) {
        long start = System.nanoTime();
        try {
            Object[] row = LocalRunner.first(c, job, text, stop);
            if (id != null) result(key, id, row == null || row[0] == null ? "0" : number(row[0]).toString(), text, ms(start));
            listener.progress(true);
            return row;
        } catch (SQLException | RuntimeException e) {
            lastError = Relations.message(e);
            if (id != null) listener.result(new Runs.Result(key, id, null, false, lastError, text, ms(start)), null);
            listener.progress(false);
            return null;
        }
    }

    private void result(String key, String id, String value, String text) {
        result(key, id, value, text, 0L);
    }

    private void result(String key, String id, String value, String text, long ms) {
        listener.result(new Runs.Result(key, id, value, true, null, text, ms), null);
    }

    private static BigDecimal number(Object o) {
        if (o == null) return BigDecimal.ZERO;
        if (o instanceof BigDecimal b) return b;
        if (o instanceof Number n) return new BigDecimal(n.toString());
        return new BigDecimal(String.valueOf(o).strip());
    }

    /** The average: the sum ÷ the count of values, worked out by Data Quality as for the column analysis's mean. */
    static String avg(Object sum, Object count) {
        if (sum == null || count == null) return null;
        BigDecimal n = number(count);
        if (n.signum() == 0) return null;
        return LocalRunner.plain(number(sum).divide(n, MathContext.DECIMAL128));
    }

    private static long ms(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
