package org.talaxia.dq.analyses;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

/**
 * The matching of a match analysis, on rows already read: blocks by the blocking key, every pair of a block scored with
 * the rules, matched pairs joined into groups (a row in two pairs joins both groups). No database here.
 *
 * <p>
 * A rule's score is the weighted mean of its columns' similarities. A pair matches when any rule reaches its threshold;
 * its score is the best of the rules that match, and it is confident when that rule's confident threshold is reached too.
 * A group with a pair that is not confident is to review.
 */
final class Matching {
    private Matching() {
    }

    /** A matched pair: rows a and b (a &lt; b), the score, the rule (its index) and whether it is confident. */
    record Pair(int a, int b, double score, int rule, boolean confident) {
    }

    /** A group: its rows (ascending), its matched pairs (positions within rows; the weakest, at most 200), to review, the lowest pair score. */
    record Group(List<Integer> rows, List<Pair> pairs, boolean review, double minScore) {
    }

    record Block(String key, int size, boolean tooLarge) {
    }

    record Outcome(int rows, int notBlocked, int blocks, int largestBlock, int blocksTooLarge, int rowsTooLarge, long pairsCompared,
            int pairsMatched, List<Group> groups, List<Block> largestBlocks) {
        int rowsNotBlocked() {
            return notBlocked;
        }

        int rowsInGroups() {
            return groups.stream().mapToInt(g -> g.rows().size()).sum();
        }
    }

    /** Values of the rows, prepared per rule column (trimmed, lower case unless exact; blank is null). */
    static final class Prepared {
        final Analyses.Match match;
        final String[][][] values; // [rule][column][row]

        Prepared(Analyses.Match match, List<String> columns, List<String[]> rows) {
            this.match = match;
            Map<String, Integer> at = index(columns);
            values = new String[match.rules().size()][][];
            for (int r = 0; r < match.rules().size(); r++) {
                List<Analyses.RuleColumn> cols = match.rules().get(r).columns();
                values[r] = new String[cols.size()][rows.size()];
                for (int c = 0; c < cols.size(); c++) {
                    int k = at.get(cols.get(c).column());
                    String f = cols.get(c).function();
                    for (int i = 0; i < rows.size(); i++) values[r][c][i] = MatchFunctions.prepare(f, rows.get(i)[k]);
                }
            }
        }

        /** The similarity of each column of a rule for rows i and j. */
        double[] similarities(int rule, int i, int j) {
            List<Analyses.RuleColumn> cols = match.rules().get(rule).columns();
            double[] out = new double[cols.size()];
            for (int c = 0; c < cols.size(); c++) {
                String a = values[rule][c][i];
                String b = values[rule][c][j];
                if (a == null || b == null) {
                    out[c] = switch (cols.get(c).nulls()) {
                        case "ANY" -> 1;
                        case "NULLS" -> a == null && b == null ? 1 : 0;
                        default -> 0;
                    };
                } else {
                    out[c] = MatchFunctions.similarity(cols.get(c).function(), a, b);
                }
            }
            return out;
        }

        double score(int rule, int i, int j) {
            List<Analyses.RuleColumn> cols = match.rules().get(rule).columns();
            double[] s = similarities(rule, i, j);
            double sum = 0, weights = 0;
            for (int c = 0; c < cols.size(); c++) {
                sum += s[c] * cols.get(c).weight();
                weights += cols.get(c).weight();
            }
            return weights == 0 ? 0 : sum / weights;
        }

        /** The pair, matched or not: best score of the rules that match, else the best score of all (rule -1). */
        Pair compare(int i, int j) {
            double best = -1, any = 0;
            int rule = -1;
            boolean confident = false;
            for (int r = 0; r < match.rules().size(); r++) {
                double s = score(r, i, j);
                any = Math.max(any, s);
                Analyses.Rule ru = match.rules().get(r);
                if (s >= ru.threshold() - 1e-9 && s > best) {
                    best = s;
                    rule = r;
                    confident = s >= ru.confident() - 1e-9;
                }
            }
            return rule < 0 ? new Pair(i, j, any, -1, false) : new Pair(i, j, best, rule, confident);
        }
    }

    static Map<String, Integer> index(List<String> columns) {
        Map<String, Integer> at = new HashMap<>();
        for (int k = 0; k < columns.size(); k++) at.put(columns.get(k), k);
        return at;
    }

    /** The blocks: rows by blocking key, in order of first appearance; rows with no key (a null part) are left out. */
    static Map<String, List<Integer>> blocks(Analyses.Match m, List<String> columns, List<String[]> rows) {
        Map<String, Integer> at = index(columns);
        Map<String, List<Integer>> out = new LinkedHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            String key = blockKey(m, at, rows.get(i));
            if (key != null) out.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
        }
        return out;
    }

    static String blockKey(Analyses.Match m, Map<String, Integer> at, String[] row) {
        StringBuilder b = new StringBuilder();
        for (Analyses.BlockingKey k : m.blocking()) {
            String part = MatchFunctions.key(k.function(), k.n(), row[at.get(k.column())]);
            if (part == null) return null;
            if (b.length() > 0) b.append(" · ");
            b.append(part);
        }
        return b.toString();
    }

    static Outcome run(Analyses.Match m, List<String> columns, List<String[]> rows, int maxBlock, BooleanSupplier stopped) {
        Map<String, List<Integer>> blocks = blocks(m, columns, rows);
        Prepared p = new Prepared(m, columns, rows);
        int blocked = blocks.values().stream().mapToInt(List::size).sum();
        List<Block> all = new ArrayList<>();
        List<List<Integer>> work = new ArrayList<>();
        int tooLarge = 0, rowsTooLarge = 0, largest = 0;
        for (Map.Entry<String, List<Integer>> e : blocks.entrySet()) {
            int n = e.getValue().size();
            largest = Math.max(largest, n);
            boolean big = n > maxBlock;
            all.add(new Block(e.getKey(), n, big));
            if (big) {
                tooLarge++;
                rowsTooLarge += n;
            } else if (n > 1) {
                work.add(e.getValue());
            }
        }
        // a group never spans two blocks: each block's pairs make its groups, then are dropped (bounded memory)
        ConcurrentLinkedQueue<Group> found = new ConcurrentLinkedQueue<>();
        AtomicLong compared = new AtomicLong();
        AtomicLong matchedPairs = new AtomicLong();
        // the largest blocks first, so the work spreads evenly
        work.sort(Comparator.comparingInt((List<Integer> b) -> -b.size()));
        work.parallelStream().forEach(block -> {
            if (stopped.getAsBoolean()) return;
            List<Pair> local = new ArrayList<>();
            for (int x = 0; x < block.size(); x++) {
                for (int y = x + 1; y < block.size(); y++) {
                    Pair pair = p.compare(block.get(x), block.get(y));
                    if (pair.rule() >= 0) local.add(new Pair(x, y, pair.score(), pair.rule(), pair.confident()));
                }
                compared.addAndGet(block.size() - x - 1);
            }
            matchedPairs.addAndGet(local.size());
            for (Group g : groups(block.size(), local)) {
                List<Integer> rowsOf = g.rows().stream().map(block::get).toList();
                found.add(new Group(rowsOf, g.pairs(), g.review(), g.minScore()));
            }
        });
        List<Group> groups = new ArrayList<>(found);
        groups.sort(Comparator.comparingInt((Group g) -> -g.rows().size()).thenComparingInt(g -> g.rows().get(0)));
        all.sort(Comparator.comparingInt((Block b) -> -b.size()));
        return new Outcome(rows.size(), rows.size() - blocked, blocks.size(), largest, tooLarge, rowsTooLarge, compared.get(), (int) matchedPairs.get(),
                groups, List.copyOf(all.subList(0, Math.min(10, all.size()))));
    }

    /** The pairs a group keeps: at most this many, the weakest first (those worth a look). */
    static final int PAIRS_KEPT = 200;

    /** Matched pairs joined into groups (union-find): largest first, then by their first row. */
    static List<Group> groups(int n, List<Pair> pairs) {
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) parent[i] = i;
        for (Pair p : pairs) {
            int a = find(parent, p.a()), b = find(parent, p.b());
            if (a != b) parent[Math.max(a, b)] = Math.min(a, b);
        }
        Map<Integer, List<Integer>> members = new HashMap<>();
        Map<Integer, List<Pair>> edges = new HashMap<>();
        for (Pair p : pairs) {
            int root = find(parent, p.a());
            edges.computeIfAbsent(root, k -> new ArrayList<>()).add(p);
        }
        for (int root : edges.keySet()) members.put(root, new ArrayList<>());
        for (int i = 0; i < n; i++) {
            List<Integer> m = members.get(find(parent, i));
            if (m != null) m.add(i);
        }
        List<Group> out = new ArrayList<>();
        for (Map.Entry<Integer, List<Integer>> e : members.entrySet()) {
            List<Integer> rows = e.getValue();
            Map<Integer, Integer> pos = new HashMap<>();
            for (int k = 0; k < rows.size(); k++) pos.put(rows.get(k), k);
            List<Pair> local = new ArrayList<>();
            double min = 1;
            boolean review = false;
            for (Pair p : edges.get(e.getKey())) {
                local.add(new Pair(pos.get(p.a()), pos.get(p.b()), p.score(), p.rule(), p.confident()));
                min = Math.min(min, p.score());
                review |= !p.confident();
            }
            local.sort(Comparator.comparingDouble(Pair::score).thenComparingInt(Pair::a).thenComparingInt(Pair::b));
            if (local.size() > PAIRS_KEPT) local = new ArrayList<>(local.subList(0, PAIRS_KEPT));
            out.add(new Group(List.copyOf(rows), List.copyOf(local), review, min));
        }
        out.sort(Comparator.comparingInt((Group g) -> -g.rows().size()).thenComparingInt(g -> g.rows().get(0)));
        return out;
    }

    private static int find(int[] parent, int i) {
        while (parent[i] != i) {
            parent[i] = parent[parent[i]];
            i = parent[i];
        }
        return i;
    }

    /** Group sizes as the results chart them: 2, 3, 4–5, 6–10, 11+. */
    static Map<String, Long> sizes(List<Group> groups) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (String s : List.of("2", "3", "4–5", "6–10", "11+")) out.put(s, 0L);
        for (Group g : groups) {
            int n = g.rows().size();
            String k = n == 2 ? "2" : n == 3 ? "3" : n <= 5 ? "4–5" : n <= 10 ? "6–10" : "11+";
            out.merge(k, 1L, Long::sum);
        }
        return out;
    }
}
