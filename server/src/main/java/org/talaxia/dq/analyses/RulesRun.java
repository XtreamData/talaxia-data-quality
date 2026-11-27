package org.talaxia.dq.analyses;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.talaxia.dq.connections.Jdbc;

/**
 * The run of a table analysis (0.7.0): per business rule, the table's rows (with the row filter), those that meet the
 * rule and those that fail it; then the rows that meet every rule. A row fails when the condition is false or unknown (a
 * null in it): {@code CASE WHEN condition THEN 1 ELSE 0 END}.
 *
 * <ul>
 * <li>No join: {@code SUM(CASE WHEN condition ...)} over the table (alias {@code a}).</li>
 * <li>Join, same connection: the row meets the rule when {@code EXISTS (SELECT 1 FROM joined b WHERE b.y = a.x ... AND
 * condition)}.</li>
 * <li>Join, another connection: the row meets the rule when its condition holds and its key is among the joined table's
 * keys; Data Quality reads the table's keys grouped with the condition's outcome, and the joined table's keys (at most
 * {@value Relations#KEYS} each).</li>
 * </ul>
 *
 * Figures: per rule (column: its ref) {@code rule:rows}, {@code rule:met}, {@code rule:failed}; for the table (column
 * '') {@code rowCount} and {@code rules:allMet}. Scores: met ÷ rows per rule, all met ÷ rows for the table.
 */
final class RulesRun {

    /** The rules of a run, resolved, and the connections of joins to other connections (by id). */
    record Context(List<Rules.Rule> rules, Map<Long, Jdbc.Target> others) {
    }

    private final Runner.Job job;
    private final Connection c;
    private final LocalRunner.Sql sql;
    private final Jdbc jdbc;
    private final Runner.Stop stop;

    RulesRun(Runner.Job job, Connection c, LocalRunner.Sql sql, Jdbc jdbc, Runner.Stop stop) {
        this.job = job;
        this.c = c;
        this.sql = sql;
        this.jdbc = jdbc;
        this.stop = stop;
    }

    private Context ctx() {
        return job.rules();
    }

    boolean across(Rules.Rule r) {
        return r.join() != null && r.join().connectionId() != null && ctx().others().containsKey(r.join().connectionId());
    }

    /** The joined table, as SQL of the analysis's connection. */
    private String joined(Rules.Join j) {
        String kind = j.containerKind() == null ? job.containerKind() : j.containerKind();
        String container = j.container() == null ? job.container() : j.container();
        return LocalRunner.Sql.table(sql.quote, kind, container, j.table());
    }

    /** The condition under which a row (alias a) meets a rule of the analysis's connection; for a rule across connections, its own condition. */
    String meets(Rules.Rule r) {
        String cond = r.condition() == null ? null : "(" + r.condition() + ")";
        Rules.Join j = r.join();
        if (j == null || across(r)) return cond == null ? "1 = 1" : cond;
        List<String> on = new ArrayList<>();
        for (int k = 0; k < j.columnsA().size(); k++) on.add("b." + sql.q(j.columnsB().get(k)) + " = a." + sql.q(j.columnsA().get(k)));
        return "EXISTS (SELECT 1 FROM " + joined(j) + " b WHERE " + String.join(" AND ", on) + (cond == null ? "" : " AND " + cond) + ")";
    }

    static String flag(String condition) {
        return "CASE WHEN " + condition + " THEN 1 ELSE 0 END";
    }

    String from() {
        String f = sql.filter();
        return " FROM " + sql.table + " a" + (f == null ? "" : " WHERE " + f);
    }

    record Count(long rows, long met, String sql) {
    }

    /** A rule's rows and rows that meet it. */
    Count count(Rules.Rule r) throws SQLException {
        if (!across(r)) {
            String text = "SELECT COUNT(*), SUM(" + flag(meets(r)) + ")" + from();
            Object[] row = LocalRunner.first(c, job, text, stop);
            return new Count(n(row, 0), n(row, 1), text);
        }
        Keys k = keys(r);
        long rows = 0, met = 0;
        for (Group g : k.groups()) {
            rows += g.count();
            if (g.flags()[0] && g.keys().get(0) != null && k.other().get(0).contains(g.keys().get(0))) met += g.count();
        }
        return new Count(rows, met, k.sql());
    }

    /** The rows that meet every rule. */
    Count all() throws SQLException {
        List<Rules.Rule> same = ctx().rules().stream().filter(r -> !across(r)).toList();
        List<Rules.Rule> cross = ctx().rules().stream().filter(this::across).toList();
        String sameAll = same.isEmpty() ? "1 = 1" : String.join(" AND ", same.stream().map(this::meets).map(m -> "(" + m + ")").toList());
        if (cross.isEmpty()) {
            String text = "SELECT COUNT(*), SUM(" + flag(sameAll) + ")" + from();
            Object[] row = LocalRunner.first(c, job, text, stop);
            return new Count(n(row, 0), n(row, 1), text);
        }
        // group by every cross rule's key, with the outcome of the rest: Data Quality looks the keys up
        List<String> select = new ArrayList<>();
        List<Set<String>> other = new ArrayList<>();
        List<Integer> width = new ArrayList<>();
        for (Rules.Rule r : cross) {
            for (String col : r.join().columnsA()) select.add("a." + sql.q(col));
            width.add(r.join().columnsA().size());
            other.add(otherKeys(r));
        }
        List<String> flags = new ArrayList<>(List.of(flag(sameAll)));
        for (Rules.Rule r : cross) flags.add(flag(meets(r)));
        List<Group> groups = grouped(select, width, flags);
        long rows = 0, met = 0;
        for (Group g : groups) {
            rows += g.count();
            boolean ok = true;
            for (boolean f : g.flags()) ok &= f;
            for (int i = 0; ok && i < cross.size(); i++) ok = g.keys().get(i) != null && other.get(i).contains(g.keys().get(i));
            if (ok) met += g.count();
        }
        return new Count(rows, met, "SELECT " + String.join(", ", select) + ", " + String.join(", ", flags) + ", COUNT(*)" + from() + " GROUP BY ...\n"
                + "-- keys looked up in Data Quality");
    }

    record Group(List<String> keys, boolean[] flags, long count) {
    }

    record Keys(List<Group> groups, List<Set<String>> other, String sql) {
    }

    private Keys keys(Rules.Rule r) throws SQLException {
        List<String> select = r.join().columnsA().stream().map(col -> "a." + sql.q(col)).toList();
        List<String> flags = List.of(flag(meets(r)));
        List<Group> groups = grouped(select, List.of(select.size()), flags);
        Set<String> other = otherKeys(r);
        String text = "SELECT " + String.join(", ", select) + ", " + flags.get(0) + ", COUNT(*)" + from() + " GROUP BY " + String.join(", ", select)
                + ", " + flags.get(0) + "\n-- each key looked up in " + r.join().table() + " (another connection) by Data Quality";
        return new Keys(groups, List.of(other), text);
    }

    /**
     * The table's rows grouped by key columns and flags (at most {@value Relations#KEYS} groups). keys: one normalised key
     * per width of columns, in order (null when a part is null); flags: the flags' outcomes.
     */
    private List<Group> grouped(List<String> select, List<Integer> widths, List<String> flags) throws SQLException {
        String cols = String.join(", ", select);
        String fl = String.join(", ", flags);
        String text = "SELECT " + cols + ", " + fl + ", COUNT(*)" + from() + " GROUP BY " + cols + ", " + fl;
        List<Group> out = new ArrayList<>();
        Statement s = LocalRunner.statement(c, job, stop);
        try (s) {
            s.setMaxRows(Relations.KEYS + 2);
            try (ResultSet rs = s.executeQuery(text)) {
                while (rs.next()) {
                    if (out.size() > Relations.KEYS) {
                        throw new IllegalStateException("More than " + String.format("%,d", Relations.KEYS)
                                + " distinct keys: a rule across connections compares at most " + String.format("%,d", Relations.KEYS) + ".");
                    }
                    List<String> keys = new ArrayList<>();
                    int at = 1;
                    for (int w : widths) {
                        Object[] key = new Object[w];
                        for (int k = 0; k < w; k++) key[k] = rs.getObject(at + k);
                        keys.add(Relations.norm(key));
                        at += w;
                    }
                    boolean[] f = new boolean[flags.size()];
                    for (int k = 0; k < flags.size(); k++) f[k] = rs.getInt(select.size() + k + 1) == 1;
                    out.add(new Group(keys, f, rs.getLong(select.size() + flags.size() + 1)));
                }
            }
        } finally {
            stop.remove(s);
        }
        return out;
    }

    /** The joined table's keys (another connection): distinct, not null. */
    private Set<String> otherKeys(Rules.Rule r) throws SQLException {
        Rules.Join j = r.join();
        Jdbc.Target t = ctx().others().get(j.connectionId());
        try (Connection o = jdbc.open(t)) {
            DatabaseMetaData md = o.getMetaData();
            String q = LocalRunner.quote(md);
            String table = LocalRunner.Sql.table(q, j.containerKind() == null ? "none" : j.containerKind(), j.container(), j.table());
            Relations.Side side = new Relations.Side("B", o, q, table, j.columnsB());
            Relations.Keys k = Relations.keys(side, job, stop);
            return new HashSet<>(k.counts().keySet());
        }
    }

    // ----------------------------------------------------------------------------------------------------- the run

    void run(Runner.Listener listener, String product) {
        List<Rules.Rule> rules = ctx().rules();
        listener.started(product, rules.size() + 2);
        String count = "SELECT COUNT(*)" + from();
        long start = System.nanoTime();
        try {
            Object[] row = LocalRunner.first(c, job, count, stop);
            listener.result(new Runs.Result("", "rowCount", String.valueOf(n(row, 0)), true, null, count, ms(start)), null);
            listener.rowCount(n(row, 0));
            listener.progress(true);
        } catch (SQLException | RuntimeException e) {
            listener.result(new Runs.Result("", "rowCount", null, false, Relations.message(e), count, ms(start)), null);
            listener.progress(false);
        }
        for (Rules.Rule r : rules) {
            if (stop.stopped()) return;
            start = System.nanoTime();
            try {
                Count k = count(r);
                listener.result(new Runs.Result(r.ref(), "rule:rows", String.valueOf(k.rows()), true, null, k.sql(), ms(start)), null);
                listener.result(new Runs.Result(r.ref(), "rule:met", String.valueOf(k.met()), true, null, k.sql(), 0L), null);
                listener.result(new Runs.Result(r.ref(), "rule:failed", String.valueOf(k.rows() - k.met()), true, null, k.sql(), 0L), null);
                listener.progress(true);
            } catch (SQLException | RuntimeException e) {
                listener.result(new Runs.Result(r.ref(), "rule:rows", null, false, Relations.message(e), null, ms(start)), null);
                listener.progress(false);
            }
        }
        if (stop.stopped()) return;
        start = System.nanoTime();
        try {
            Count all = all();
            listener.result(new Runs.Result("", "rules:allMet", String.valueOf(all.met()), true, null, all.sql(), ms(start)), null);
            listener.progress(true);
        } catch (SQLException | RuntimeException e) {
            listener.result(new Runs.Result("", "rules:allMet", null, false, Relations.message(e), null, ms(start)), null);
            listener.progress(false);
        }
    }

    // ----------------------------------------------------------------------------------------- rows that fail

    /**
     * The first rows that fail a rule (null: any rule of the analysis's connection), fetched live: SQL for the condition
     * and same-connection joins; for a rule across connections, also the rows whose key the other table lacks.
     */
    Drill.Rows failing(Rules.Rule r, int limit) throws SQLException {
        List<Rules.Rule> rules = r == null ? ctx().rules().stream().filter(x -> !across(x)).toList() : List.of(r);
        String meets = rules.isEmpty() ? "1 = 1" : String.join(" AND ", rules.stream().map(this::meets).map(m -> "(" + m + ")").toList());
        String failCond = flag(meets) + " = 0";
        if (r != null && across(r)) {
            // a null key fails too: it can't be found in the other table
            failCond = "(" + failCond + " OR " + String.join(" OR ", r.join().columnsA().stream().map(col -> "a." + sql.q(col) + " IS NULL").toList()) + ")";
        }
        String w = sql.where(failCond);
        String text = "SELECT a.* FROM " + sql.table + " a WHERE " + w;
        Drill.Rows rows = select(text, List.of(), limit);
        String note = r == null && ctx().rules().stream().anyMatch(this::across) ? "Rules across connections are not included here: open their rows from each rule."
                : null;
        if (r == null || !across(r) || rows.rows().size() >= limit) return new Drill.Rows(rows.sql(), rows.columns(), rows.rows(), rows.more(), note);
        // across connections: the rows whose key the other table lacks, after those that fail the condition
        Set<String> other = otherKeys(r);
        List<String> select = r.join().columnsA().stream().map(col -> "a." + sql.q(col)).toList();
        String keysText = "SELECT DISTINCT " + String.join(", ", select) + from();
        List<Object[]> missing = new ArrayList<>();
        Statement s = LocalRunner.statement(c, job, stop);
        try (s) {
            s.setMaxRows(Relations.KEYS + 1);
            try (ResultSet rs = s.executeQuery(keysText)) {
                while (rs.next() && missing.size() < limit) {
                    Object[] key = new Object[select.size()];
                    for (int k = 0; k < key.length; k++) key[k] = rs.getObject(k + 1);
                    String nk = Relations.norm(key);
                    if (nk != null && !other.contains(nk)) missing.add(key);
                }
            }
        } finally {
            stop.remove(s);
        }
        List<List<String>> all = new ArrayList<>(rows.rows());
        boolean more = rows.more();
        if (!missing.isEmpty()) {
            List<String> or = new ArrayList<>();
            List<Object> params = new ArrayList<>();
            for (Object[] key : missing) {
                List<String> and = new ArrayList<>();
                for (int k = 0; k < key.length; k++) {
                    and.add("a." + sql.q(r.join().columnsA().get(k)) + " = ?");
                    params.add(key[k]);
                }
                or.add("(" + String.join(" AND ", and) + ")");
            }
            String byKey = "SELECT a.* FROM " + sql.table + " a WHERE " + sql.where("(" + String.join(" OR ", or) + ") AND " + flag(meets) + " = 1");
            Drill.Rows extra = select(byKey, params, limit - all.size());
            all.addAll(extra.rows());
            more |= extra.more() || missing.size() >= limit;
            text = text + ";\n" + byKey + "\n-- keys missing from " + r.join().table() + " found by Data Quality";
        }
        return new Drill.Rows(text, rows.columns().isEmpty() ? List.of() : rows.columns(), all, more, null);
    }

    private Drill.Rows select(String text, List<Object> params, int limit) throws SQLException {
        List<List<String>> rows = new ArrayList<>();
        List<String> names = new ArrayList<>();
        boolean more = false;
        try (java.sql.PreparedStatement st = c.prepareStatement(text)) {
            try {
                st.setQueryTimeout(job.queryTimeoutSeconds());
            } catch (SQLException e) {
                // no query timeout with this driver
            }
            st.setMaxRows(limit + 1);
            for (int k = 0; k < params.size(); k++) st.setObject(k + 1, params.get(k));
            try (ResultSet rs = st.executeQuery()) {
                var m = rs.getMetaData();
                for (int k = 1; k <= m.getColumnCount(); k++) names.add(m.getColumnLabel(k));
                while (rs.next()) {
                    if (rows.size() == limit) {
                        more = true;
                        break;
                    }
                    List<String> row = new ArrayList<>();
                    for (int k = 1; k <= names.size(); k++) row.add(LocalRunner.value(rs.getObject(k), null));
                    rows.add(row);
                }
            }
        }
        return new Drill.Rows(text, names, rows, more, null);
    }

    private static long n(Object[] row, int k) {
        if (row == null || row.length <= k || row[k] == null) return 0;
        Object o = row[k];
        return o instanceof Number num ? num.longValue() : new java.math.BigDecimal(String.valueOf(o).strip()).longValue();
    }

    private static long ms(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }

    /** For the API: a rule's counts on a table, without a run (Try it). */
    static Map<String, Object> tried(RulesRun run, Rules.Rule r) throws SQLException {
        Count k = run.count(r);
        Drill.Rows rows = run.failing(r, 5);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", k.rows());
        out.put("met", k.met());
        out.put("failed", k.rows() - k.met());
        out.put("sql", k.sql());
        out.put("columns", rows.columns());
        out.put("failing", rows.rows());
        return out;
    }
}
