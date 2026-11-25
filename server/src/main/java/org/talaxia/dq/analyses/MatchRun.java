package org.talaxia.dq.analyses;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The run of a match analysis (0.5.0): the table's row count, then its key, blocking, compared and date columns (at
 * most the row limit, every nth row with a sample, with the row filter), matched by {@link Matching}. Data Quality keeps
 * the figures and the groups' key values; the values read are forgotten when the run ends.
 *
 * <p>
 * Figures (column ''): {@code match:rowsRead}, {@code match:rowsInGroups}, {@code match:groups}, {@code match:review},
 * {@code match:pairsCompared}, {@code match:pairsMatched}, {@code match:blocks}, {@code match:largestBlock},
 * {@code match:blocksTooLarge}, {@code match:rowsTooLarge}, {@code match:rowsNotBlocked}, {@code match:sampleEvery};
 * values {@code match:groupSizes} (2, 3, 4–5, 6–10, 11+) and {@code match:largestBlocks} (the 10 largest blocks).
 */
final class MatchRun {
    private MatchRun() {
    }

    /** Rows read: the columns and, per row, the values as text. */
    record Read(List<String> columns, List<String[]> rows, long tableRows) {
    }

    static String select(LocalRunner.Sql sql, List<String> columns) {
        String w = sql.where(null);
        return "SELECT " + String.join(", ", columns.stream().map(sql::q).toList()) + " FROM " + sql.table + (w == null ? "" : " WHERE " + w);
    }

    /**
     * Reads the match columns: at most limit rows (every nth with a sample). Over the limit: an error saying what to do,
     * unless first is set (a sample for Try it or the block chart: the first rows).
     */
    static Read read(Connection c, Runner.Job job, LocalRunner.Sql sql, List<String> columns, int limit, Integer every, boolean first, Runner.Stop stop)
            throws SQLException {
        String text = select(sql, columns);
        int step = every == null || every < 2 ? 1 : every;
        List<String[]> rows = new ArrayList<>();
        long seen = 0;
        Statement s = LocalRunner.statement(c, job, stop);
        try (s) {
            if (first && step == 1) s.setMaxRows(limit);
            s.setFetchSize(1000);
            try (ResultSet rs = s.executeQuery(text)) {
                int n = columns.size();
                while (rs.next()) {
                    if (stop.stopped()) break;
                    if (seen++ % step != 0) continue;
                    if (rows.size() == limit) {
                        if (first) break;
                        throw new IllegalStateException("More than " + String.format("%,d", limit) + " rows to match" + (step > 1 ? " in the sample" : "")
                                + ": a match run reads at most " + String.format("%,d", limit) + ". Add a row filter, or a sample (Options).");
                    }
                    String[] row = new String[n];
                    for (int k = 0; k < n; k++) row[k] = LocalRunner.value(rs.getObject(k + 1), null);
                    rows.add(row);
                }
            }
        } finally {
            stop.remove(s);
        }
        return new Read(columns, rows, seen);
    }

    static void run(Runner.Job job, Runner.Listener listener, Runner.Stop stop, Connection c, LocalRunner.Sql sql, String product) throws SQLException {
        Analyses.Match m = job.definition().match();
        listener.started(product, 2);
        String filter = sql.filter();
        String count = "SELECT COUNT(*) FROM " + sql.table + (filter == null ? "" : " WHERE " + filter);
        long start = System.nanoTime();
        Object[] row = LocalRunner.first(c, job, count, stop);
        long rows = row == null || row[0] == null ? 0 : ((Number) row[0]).longValue();
        listener.result(new Runs.Result("", "rowCount", String.valueOf(rows), true, null, count, ms(start)), null);
        listener.rowCount(rows);
        listener.progress(true);
        int step = m.sampleEvery() == null ? 1 : m.sampleEvery();
        long expected = (rows + step - 1) / step;
        if (expected > job.limits().rows()) {
            throw new IllegalStateException(String.format("%,d", expected) + " rows to match" + (step > 1 ? " in the sample (every " + step + "th row)" : "")
                    + ": a match run reads at most " + String.format("%,d", job.limits().rows()) + ". Add a row filter, or a sample (Options).");
        }
        if (stop.stopped()) return;

        start = System.nanoTime();
        List<String> columns = m.columns();
        Read read = read(c, job, sql, columns, job.limits().rows(), m.sampleEvery(), false, stop);
        if (stop.stopped()) return;
        Matching.Outcome o = Matching.run(m, columns, read.rows(), job.limits().blockRows(), stop::stopped);
        if (stop.stopped()) return;
        String text = select(sql, columns) + (step > 1 ? "\n-- every " + step + "th row kept" : "") + "\n-- matched in Data Quality";
        long took = ms(start);
        figure(listener, "match:rowsRead", o.rows(), text, took);
        figure(listener, "match:rowsInGroups", o.rowsInGroups(), null, 0);
        figure(listener, "match:groups", o.groups().size(), null, 0);
        figure(listener, "match:review", o.groups().stream().filter(Matching.Group::review).count(), null, 0);
        figure(listener, "match:pairsCompared", o.pairsCompared(), null, 0);
        figure(listener, "match:pairsMatched", o.pairsMatched(), null, 0);
        figure(listener, "match:blocks", o.blocks(), null, 0);
        figure(listener, "match:largestBlock", o.largestBlock(), null, 0);
        figure(listener, "match:blocksTooLarge", o.blocksTooLarge(), null, 0);
        figure(listener, "match:rowsTooLarge", o.rowsTooLarge(), null, 0);
        figure(listener, "match:rowsNotBlocked", o.notBlocked(), null, 0);
        if (step > 1) figure(listener, "match:sampleEvery", step, null, 0);
        List<Runs.Value> sizes = new ArrayList<>();
        for (Map.Entry<String, Long> e : Matching.sizes(o.groups()).entrySet()) sizes.add(new Runs.Value(e.getKey(), false, false, e.getValue()));
        listener.result(new Runs.Result("", "match:groupSizes", String.valueOf(o.groups().size()), true, null, null, 0L), sizes);
        List<Runs.Value> blocks = new ArrayList<>();
        for (Matching.Block b : o.largestBlocks()) blocks.add(new Runs.Value(b.key() + (b.tooLarge() ? " (too large)" : ""), false, false, b.size()));
        listener.result(new Runs.Result("", "match:largestBlocks", String.valueOf(blocks.size()), true, null, null, 0L), blocks);

        List<Integer> keyAt = new ArrayList<>();
        for (String k : m.keyColumns()) keyAt.add(columns.indexOf(k));
        List<Runs.GroupRow> groups = new ArrayList<>();
        int no = 0;
        for (Matching.Group g : o.groups()) {
            List<List<String>> keys = new ArrayList<>();
            for (int r : g.rows()) {
                List<String> key = new ArrayList<>();
                for (int at : keyAt) key.add(read.rows().get(r)[at]);
                keys.add(key);
            }
            List<Runs.GroupPair> pairs = g.pairs().stream().map(p -> new Runs.GroupPair(p.a(), p.b(), p.score(), p.rule(), p.confident())).toList();
            groups.add(new Runs.GroupRow(++no, g.rows().size(), g.review(), g.minScore(), keys, pairs));
        }
        listener.groups(groups);
        listener.progress(true);
    }

    private static void figure(Runner.Listener l, String id, long v, String sql, long ms) {
        l.result(new Runs.Result("", id, String.valueOf(v), true, null, sql, ms), null);
    }

    private static long ms(long start) {
        return (System.nanoTime() - start) / 1_000_000;
    }
}
