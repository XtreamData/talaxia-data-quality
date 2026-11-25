package org.talaxia.dq.analyses;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.talaxia.dq.connections.Jdbc;

/**
 * The runs of redundancy and functional dependency analyses (0.4.0).
 *
 * <p>
 * Redundancy, as tdq-studio-se's Row Comparison: for each direction asked, the rows of table X whose key is found in
 * table Y, not found, or has a null (counted apart). Both tables on the analysis's connection: one query per direction
 * (NOT EXISTS). Table B on another connection: Data Quality reads each table's keys with their row counts (at most
 * {@value #KEYS} distinct keys each) and compares them itself; numbers compare by value (10 = 10.00).
 *
 * <p>
 * Functional dependency, as tdq-studio-se's Functional Dependency indicator: strength = distinct determinant values ÷
 * distinct (determinant, dependent) pairs; the conflicts are the determinant values with more than one dependent value,
 * found with GROUP BY ... HAVING. Rows with a null in either column are skipped unless nulls count as values.
 *
 * <p>
 * Figures are kept under the column '' (redundancy: {@code red:ab:rows}, {@code red:ab:found}, {@code red:ab:notFound},
 * {@code red:ab:nullKey}, the same with {@code ba}, and {@code red:bRows}) or the dependency's key "A → B"
 * ({@code fd:skipped}, {@code fd:determinants}, {@code fd:pairs}, {@code fd:strength}, {@code fd:conflicts},
 * {@code fd:conflictRows}, {@code fd:largest}; values {@code fd:largest}: the largest conflicts by rows, and {@code fd:split:<n>}: the
 * dependent values of the n-th with their rows).
 */
final class Relations {
    /** Across connections: the most distinct keys Data Quality reads from each table. */
    static final int KEYS = 200_000;
    /** The dependent values kept for each conflict shown. */
    static final int SPLIT = 50;

    private final Jdbc jdbc;
    private final Runner.Job job;
    private final Runner.Listener listener;
    private final Runner.Stop stop;
    private final Connection a;
    private final LocalRunner.Sql sql;
    private final String product;

    Relations(Jdbc jdbc, Runner.Job job, Runner.Listener listener, Runner.Stop stop, Connection a, LocalRunner.Sql sql, String product) {
        this.jdbc = jdbc;
        this.job = job;
        this.listener = listener;
        this.stop = stop;
        this.a = a;
        this.sql = sql;
        this.product = product;
    }

    // ------------------------------------------------------------------------------------------------------- redundancy

    /** A table of a redundancy analysis: its connection, its name as SQL and its key columns. */
    record Side(String name, Connection c, String quote, String table, List<String> keys) {
        String q(String column) {
            return LocalRunner.Sql.q(quote, column);
        }

        String keyList(String alias) {
            return String.join(", ", keys.stream().map(k -> (alias == null ? "" : alias + ".") + q(k)).toList());
        }

        String anyNull(String alias) {
            return String.join(" OR ", keys.stream().map(k -> (alias == null ? "" : alias + ".") + q(k) + " IS NULL").toList());
        }
    }

    /** Table A and table B of the job, B opened when it is on another connection (added to open, closed by the caller). */
    static Side[] sides(Runner.Job job, Connection a, LocalRunner.Sql sql, Jdbc jdbc, List<Connection> open) throws SQLException {
        Analyses.Redundancy r = job.definition().redundancy();
        Connection b = a;
        String quoteB = sql.quote;
        if (job.targetB() != null) {
            b = jdbc.open(job.targetB());
            open.add(b);
            quoteB = LocalRunner.quote(b.getMetaData());
        }
        Side sa = new Side("A", a, sql.quote, sql.table, r.columnsA());
        Side sb = new Side("B", b, quoteB, LocalRunner.Sql.table(quoteB, r.containerKind(), r.container(), r.table()), r.columnsB());
        return new Side[] {sa, sb};
    }

    void redundancy(List<Connection> open) throws SQLException {
        Analyses.Redundancy r = job.definition().redundancy();
        Side[] s = sides(job, a, sql, jdbc, open);
        boolean across = job.targetB() != null;
        listener.started(product, 2 + (r.ab() ? 1 : 0) + (r.ba() ? 1 : 0));
        Long rowsA = count("", "rowCount", s[0], null);
        if (rowsA != null) listener.rowCount(rowsA);
        count("", "red:bRows", s[1], null);
        Map<String, Keys> keys = new LinkedHashMap<>();
        if (r.ab() && !stop.stopped()) direction("ab", s[0], s[1], across, keys);
        if (r.ba() && !stop.stopped()) direction("ba", s[1], s[0], across, keys);
    }

    private Long count(String column, String id, Side side, String where) {
        String text = "SELECT COUNT(*) FROM " + side.table() + (where == null ? "" : " WHERE " + where);
        long start = System.nanoTime();
        try {
            Object[] row = LocalRunner.first(side.c(), job, text, stop);
            String v = row == null || row[0] == null ? "0" : String.valueOf(row[0]);
            listener.result(new Runs.Result(column, id, v, true, null, text, millis(start)), null);
            listener.progress(true);
            return Long.parseLong(v);
        } catch (SQLException | RuntimeException e) {
            listener.result(new Runs.Result(column, id, null, false, message(e), text, millis(start)), null);
            listener.progress(false);
            return null;
        }
    }

    /** X in Y: its rows, found, not found, with a null key. */
    private void direction(String id, Side x, Side y, boolean across, Map<String, Keys> keys) {
        long start = System.nanoTime();
        String text = null;
        try {
            long rows;
            long nulls;
            long missing;
            if (!across) {
                text = inDatabase(x, y);
                Object[] row = LocalRunner.first(x.c(), job, text, stop);
                rows = number(row == null ? null : row[0]);
                nulls = number(row == null ? null : row[1]);
                missing = number(row == null ? null : row[2]);
            } else {
                Keys kx = keys.computeIfAbsent(x.name(), n -> read(x));
                Keys ky = keys.computeIfAbsent(y.name(), n -> read(y));
                text = kx.sql() + ";\n" + ky.sql() + ";\n-- compared in Data Quality: the keys of the first query looked for among those of the second";
                rows = kx.rows();
                nulls = kx.nulls();
                missing = 0;
                for (Map.Entry<String, Long> e : kx.counts().entrySet()) {
                    if (!ky.counts().containsKey(e.getKey())) missing += e.getValue();
                }
            }
            long ms = millis(start);
            String prefix = "red:" + id + ":";
            listener.result(new Runs.Result("", prefix + "rows", String.valueOf(rows), true, null, text, ms), null);
            listener.result(new Runs.Result("", prefix + "found", String.valueOf(rows - nulls - missing), true, null, text, 0L), null);
            listener.result(new Runs.Result("", prefix + "notFound", String.valueOf(missing), true, null, text, 0L), null);
            listener.result(new Runs.Result("", prefix + "nullKey", String.valueOf(nulls), true, null, text, 0L), null);
            listener.progress(true);
        } catch (SQLException | RuntimeException e) {
            listener.result(new Runs.Result("", "red:" + id + ":rows", null, false, message(e), text, millis(start)), null);
            listener.progress(false);
        }
    }

    /**
     * One query: X's rows, those with a null key, those whose key Y doesn't have. A left join on Y's distinct keys (not
     * null), so the database can hash it: a NOT EXISTS inside CASE runs once per row.
     */
    static String inDatabase(Side x, Side y) {
        List<String> match = new ArrayList<>();
        List<String> notNull = new ArrayList<>();
        for (int k = 0; k < x.keys().size(); k++) {
            match.add("y." + y.q(y.keys().get(k)) + " = x." + x.q(x.keys().get(k)));
            notNull.add(y.q(y.keys().get(k)) + " IS NOT NULL");
        }
        String anyNull = x.anyNull("x");
        String firstY = "y." + y.q(y.keys().get(0));
        return "SELECT COUNT(*), SUM(CASE WHEN " + anyNull + " THEN 1 ELSE 0 END), SUM(CASE WHEN NOT (" + anyNull + ") AND " + firstY
                + " IS NULL THEN 1 ELSE 0 END) FROM " + x.table() + " x LEFT JOIN (SELECT DISTINCT " + y.keyList(null) + " FROM " + y.table() + " WHERE "
                + String.join(" AND ", notNull) + ") y ON " + String.join(" AND ", match);
    }

    /** X's rows that Y doesn't have: the condition on X. */
    static String notFound(Side x, Side y) {
        List<String> match = new ArrayList<>();
        for (int k = 0; k < x.keys().size(); k++) match.add("y." + y.q(y.keys().get(k)) + " = x." + x.q(x.keys().get(k)));
        return "NOT (" + x.anyNull("x") + ") AND NOT EXISTS (SELECT 1 FROM " + y.table() + " y WHERE " + String.join(" AND ", match) + ")";
    }

    /** A table's keys: rows per key (not null), one raw key each (for fetching rows back), rows with a null key. */
    record Keys(Map<String, Long> counts, Map<String, Object[]> raw, long rows, long nulls, String sql) {
    }

    private Keys read(Side side) {
        try {
            return keys(side, job, stop);
        } catch (SQLException e) {
            throw new Jdbc.SourceError(Jdbc.sqlMessage(e));
        }
    }

    static Keys keys(Side side, Runner.Job job, Runner.Stop stop) throws SQLException {
        String list = side.keyList(null);
        String text = "SELECT " + list + ", COUNT(*) FROM " + side.table() + " GROUP BY " + list;
        Map<String, Long> counts = new LinkedHashMap<>();
        Map<String, Object[]> raw = new LinkedHashMap<>();
        long rows = 0;
        long nulls = 0;
        int n = side.keys().size();
        Statement s = LocalRunner.statement(side.c(), job, stop);
        try (s) {
            s.setMaxRows(KEYS + 2);
            try (ResultSet rs = s.executeQuery(text)) {
                int groups = 0;
                while (rs.next()) {
                    if (++groups > KEYS + 1) {
                        throw new IllegalStateException("Table " + side.name() + " has more than " + String.format("%,d", KEYS)
                                + " distinct keys: across connections Data Quality compares at most " + String.format("%,d", KEYS) + ".");
                    }
                    Object[] key = new Object[n];
                    for (int k = 0; k < n; k++) key[k] = rs.getObject(k + 1);
                    long c = rs.getLong(n + 1);
                    rows += c;
                    String norm = norm(key);
                    if (norm == null) {
                        nulls += c;
                    } else {
                        counts.merge(norm, c, Long::sum);
                        raw.putIfAbsent(norm, key);
                    }
                }
            }
        } finally {
            stop.remove(s);
        }
        return new Keys(counts, raw, rows, nulls, text);
    }

    /** A key as Data Quality compares it: null when a part is null; numbers by value (10 and 10.00 are one key). */
    static String norm(Object[] key) {
        StringBuilder b = new StringBuilder();
        for (int k = 0; k < key.length; k++) {
            Object o = key[k];
            if (o == null) return null;
            if (k > 0) b.append('\u0001');
            if (o instanceof Double || o instanceof Float) b.append(plain(BigDecimal.valueOf(((Number) o).doubleValue())));
            else if (o instanceof BigDecimal d) b.append(plain(d));
            else if (o instanceof Number num) b.append(plain(new BigDecimal(num.toString())));
            else b.append(LocalRunner.value(o, null));
        }
        return b.toString();
    }

    private static String plain(BigDecimal d) {
        return d.signum() == 0 ? "0" : d.stripTrailingZeros().toPlainString();
    }

    // --------------------------------------------------------------------------------------------- functional dependency

    void dependency() {
        Analyses.Dependency d = job.definition().dependency();
        listener.started(product, 1 + d.pairs().size() * (d.nulls() ? 5 : 6));
        String filter = sql.filter();
        String text = "SELECT COUNT(*) FROM " + sql.table + (filter == null ? "" : " WHERE " + filter);
        long start = System.nanoTime();
        try {
            Object[] row = LocalRunner.first(a, job, text, stop);
            long rows = number(row == null ? null : row[0]);
            listener.result(new Runs.Result("", "rowCount", String.valueOf(rows), true, null, text, millis(start)), null);
            listener.rowCount(rows);
            listener.progress(true);
        } catch (SQLException | RuntimeException e) {
            listener.result(new Runs.Result("", "rowCount", null, false, message(e), text, millis(start)), null);
            listener.progress(false);
        }
        for (Analyses.Pair p : d.pairs()) {
            if (stop.stopped()) return;
            pair(p, d.nulls());
        }
    }

    /** The SQL of a dependency's figures. */
    static final class DependencySql {
        final String determinant;
        final String dependent;
        final String condition;
        final LocalRunner.Sql sql;

        DependencySql(LocalRunner.Sql sql, Analyses.Pair p, boolean nulls) {
            this.sql = sql;
            this.determinant = sql.q(p.determinant());
            this.dependent = sql.q(p.dependent());
            this.condition = nulls ? null : determinant + " IS NOT NULL AND " + dependent + " IS NOT NULL";
        }

        String from(String extra) {
            String c = condition == null ? extra : extra == null ? condition : condition + " AND " + extra;
            String w = sql.where(c);
            return " FROM " + sql.table + (w == null ? "" : " WHERE " + w);
        }

        String pairs() {
            return "SELECT DISTINCT " + determinant + ", " + dependent + from(null);
        }

        /** The determinant values in conflict. */
        String conflicting() {
            return "SELECT " + determinant + " FROM (" + pairs() + ") p GROUP BY " + determinant + " HAVING COUNT(*) > 1";
        }

        String skipped() {
            return "SELECT COUNT(*) FROM " + sql.table + " WHERE " + sql.where("(" + determinant + " IS NULL OR " + dependent + " IS NULL)");
        }

        String determinants() {
            return "SELECT COUNT(*) FROM (SELECT DISTINCT " + determinant + from(null) + ") d";
        }

        String pairCount() {
            return "SELECT COUNT(*) FROM (" + pairs() + ") d";
        }

        String conflicts() {
            return "SELECT COUNT(*) FROM (" + conflicting() + ") c";
        }

        String conflictRows() {
            return "SELECT COUNT(*)" + from(determinant + " IN (" + conflicting() + ")");
        }

        String largest() {
            return "SELECT " + determinant + ", COUNT(*)" + from(determinant + " IN (" + conflicting() + ")") + " GROUP BY " + determinant
                    + " ORDER BY COUNT(*) DESC";
        }

        /** The dependent values of one determinant value (a parameter, or null). */
        String split(boolean isNull) {
            return "SELECT " + dependent + ", COUNT(*)" + from(determinant + (isNull ? " IS NULL" : " = ?")) + " GROUP BY " + dependent
                    + " ORDER BY COUNT(*) DESC";
        }
    }

    private void pair(Analyses.Pair p, boolean nulls) {
        DependencySql q = new DependencySql(sql, p, nulls);
        String key = p.key();
        if (!nulls) one(key, "fd:skipped", q.skipped());
        Long determinants = one(key, "fd:determinants", q.determinants());
        Long pairs = one(key, "fd:pairs", q.pairCount());
        Long conflicts = one(key, "fd:conflicts", q.conflicts());
        one(key, "fd:conflictRows", q.conflictRows());
        if (determinants != null && pairs != null) {
            String strength = pairs == 0 ? "100" : LocalRunner.plain(BigDecimal.valueOf(determinants * 100L)
                    .divide(BigDecimal.valueOf(pairs), java.math.MathContext.DECIMAL128));
            listener.result(new Runs.Result(key, "fd:strength", strength, true, null, q.determinants() + ";\n" + q.pairCount(), 0L), null);
        } else {
            listener.result(new Runs.Result(key, "fd:strength", null, false, "Not worked out: the distinct values or pairs failed.", null, 0L), null);
        }
        if (stop.stopped()) return;
        String text = q.largest();
        long start = System.nanoTime();
        try {
            List<Object> raw = new ArrayList<>();
            List<Runs.Value> values = new ArrayList<>();
            if (conflicts == null || conflicts > 0) {
                Statement s = LocalRunner.statement(a, job, stop);
                try (s) {
                    s.setMaxRows(job.definition().frequencyValues());
                    try (ResultSet rs = s.executeQuery(text)) {
                        while (rs.next() && values.size() < job.definition().frequencyValues()) {
                            Object v = rs.getObject(1);
                            raw.add(v);
                            values.add(new Runs.Value(LocalRunner.value(v, null), v == null, false, rs.getLong(2)));
                        }
                    }
                } finally {
                    stop.remove(s);
                }
            }
            listener.result(new Runs.Result(key, "fd:largest", String.valueOf(values.size()), true, null, text, millis(start)), values);
            for (int k = 0; k < raw.size() && !stop.stopped(); k++) {
                Object v = raw.get(k);
                List<Runs.Value> split = split(q, v);
                listener.result(new Runs.Result(key, "fd:split:" + k, String.valueOf(split.size()), true, null, q.split(v == null), 0L), split);
            }
            listener.progress(true);
        } catch (SQLException | RuntimeException e) {
            listener.result(new Runs.Result(key, "fd:largest", null, false, message(e), text, millis(start)), null);
            listener.progress(false);
        }
    }

    private List<Runs.Value> split(DependencySql q, Object v) throws SQLException {
        PreparedStatement ps = a.prepareStatement(q.split(v == null));
        stop.add(ps);
        try (ps) {
            try {
                ps.setQueryTimeout(job.queryTimeoutSeconds());
            } catch (SQLException e) {
                // no query timeouts with this driver
            }
            ps.setMaxRows(SPLIT);
            if (v != null) ps.setObject(1, v);
            List<Runs.Value> out = new ArrayList<>();
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next() && out.size() < SPLIT) {
                    Object b = rs.getObject(1);
                    out.add(new Runs.Value(LocalRunner.value(b, null), b == null, false, rs.getLong(2)));
                }
            }
            return out;
        } finally {
            stop.remove(ps);
        }
    }

    /** One count; its figure, or a failed figure (null). */
    private Long one(String key, String id, String text) {
        long start = System.nanoTime();
        try {
            Object[] row = LocalRunner.first(a, job, text, stop);
            long v = number(row == null ? null : row[0]);
            listener.result(new Runs.Result(key, id, String.valueOf(v), true, null, text, millis(start)), null);
            listener.progress(true);
            return v;
        } catch (SQLException | RuntimeException e) {
            listener.result(new Runs.Result(key, id, null, false, message(e), text, millis(start)), null);
            listener.progress(false);
            return null;
        }
    }

    // ---------------------------------------------------------------------------------------------------------- helpers

    private static long number(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.longValue();
        return new BigDecimal(String.valueOf(o).strip()).longValue();
    }

    private static long millis(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    static String message(Exception e) {
        if (e instanceof SQLException s) return Jdbc.sqlMessage(s);
        return e.getMessage() == null ? e.toString() : e.getMessage();
    }
}
