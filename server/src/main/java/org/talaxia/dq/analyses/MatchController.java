package org.talaxia.dq.analyses;

import java.security.Principal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.talaxia.dq.audit.Audit;
import org.talaxia.dq.connections.Connections;
import org.talaxia.dq.connections.Jdbc;
import org.talaxia.dq.connections.Secrets;
import org.talaxia.dq.projects.ProjectAccess;
import org.talaxia.dq.settings.Settings;

/**
 * Match analyses (0.5.0), beyond what every analysis has:
 *
 * <pre>
 * GET  /api/match/functions                           the matching functions, by library
 * POST /api/projects/{p}/match/blocks {Body}          block sizes of the blocking key, on the first 10,000 rows (Data Stewards)
 * POST /api/projects/{p}/match/try {Body}             the rules on the first 1,000 rows: pairs with their values and scores (Data Stewards)
 * GET  /api/projects/{p}/runs/{run}/groups            a run's groups: largest first (review, key, offset, limit)
 * POST /api/projects/{p}/runs/{run}/groups/{n}/rows   a group's rows, fetched live by key, its pairs and a suggested master (Data Stewards)
 * </pre>
 */
@RestController
public class MatchController {
    static final int BLOCK_SAMPLE = 10_000;
    static final int TRY_ROWS = 1_000;
    static final int TRY_PAIRS = 300;

    public record BlockSizes(int rowsSampled, int blocks, int largest, int notBlocked, int blockLimit, List<Runs.Value> sizes,
            List<Runs.Value> largestBlocks) {
    }

    /** A pair of Try it: the two rows' values (key and compared columns), the best score, the rule, each rule column's similarity. */
    public record TryPair(Map<String, String> a, Map<String, String> b, double score, String rule, boolean matched, boolean confident,
            List<List<Double>> similarities) {
    }

    public record TryResult(int rows, long pairsCompared, int matched, int review, int groups, List<String> columns, List<TryPair> pairs) {
    }

    /** One row of a group, as fetched; differs: per pair, the compared columns that are not alike (similarity below 1). */
    public record GroupRows(String sql, List<String> columns, List<List<String>> rows, int master, List<PairView> pairs, String note) {
    }

    public record PairView(int a, int b, double score, String rule, boolean confident, List<String> differs) {
    }

    private final ProjectAccess access;
    private final Analyses analyses;
    private final Runs runs;
    private final Connections connections;
    private final Secrets secrets;
    private final Jdbc jdbc;
    private final Settings settings;
    private final Audit audit;

    public MatchController(ProjectAccess access, Analyses analyses, Runs runs, Connections connections, Secrets secrets, Jdbc jdbc, Settings settings,
            Audit audit) {
        this.access = access;
        this.analyses = analyses;
        this.runs = runs;
        this.connections = connections;
        this.secrets = secrets;
        this.jdbc = jdbc;
        this.settings = settings;
        this.audit = audit;
    }

    @GetMapping("/api/match/functions")
    public Map<String, Object> functions() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("libraries", MatchFunctions.byLibrary());
        out.put("note", "Talend's dataquality-record-linkage is not in this build: its repository could not be reached. Its functions join when it can.");
        return out;
    }

    // ------------------------------------------------------------------------------------------------ before a run

    @PostMapping("/api/projects/{projectId}/match/blocks")
    public BlockSizes blocks(@PathVariable long projectId, @RequestBody Analyses.Body body, Principal principal) {
        access.steward(projectId, principal);
        Analyses.Match m = Analyses.match(body.match());
        Source s = source(projectId, body);
        int limit = RunService.limits(settings).blockRows();
        return s.with((c, job, sql) -> {
            MatchRun.Read read = MatchRun.read(c, job, sql, m.columns(), BLOCK_SAMPLE, null, true, new Runner.Stop());
            Map<String, List<Integer>> blocks = Matching.blocks(m, read.columns(), read.rows());
            Map<String, Long> sizes = new LinkedHashMap<>();
            String over = "over " + String.format("%,d", limit);
            for (String k : List.of("1", "2–10", "11–100", "101–500", "501–" + String.format("%,d", limit), over)) sizes.put(k, 0L);
            int largest = 0, blocked = 0;
            for (List<Integer> b : blocks.values()) {
                int n = b.size();
                blocked += n;
                largest = Math.max(largest, n);
                String k = n == 1 ? "1" : n <= 10 ? "2–10" : n <= 100 ? "11–100" : n <= 500 ? "101–500" : n <= limit ? "501–" + String.format("%,d", limit)
                        : over;
                sizes.merge(k, 1L, Long::sum);
            }
            List<Runs.Value> top = blocks.entrySet().stream().sorted(Comparator.comparingInt((Map.Entry<String, List<Integer>> e) -> -e.getValue().size()))
                    .limit(5).map(e -> new Runs.Value(e.getKey(), false, false, e.getValue().size())).toList();
            List<Runs.Value> chart = sizes.entrySet().stream().map(e -> new Runs.Value(e.getKey(), false, false, e.getValue())).toList();
            return new BlockSizes(read.rows().size(), blocks.size(), largest, read.rows().size() - blocked, limit, chart, top);
        });
    }

    @PostMapping("/api/projects/{projectId}/match/try")
    public TryResult tryIt(@PathVariable long projectId, @RequestBody Analyses.Body body, Principal principal) {
        access.steward(projectId, principal);
        Analyses.Match m = Analyses.match(body.match());
        Source s = source(projectId, body);
        TryResult result = s.with((c, job, sql) -> {
            List<String> columns = m.columns();
            MatchRun.Read read = MatchRun.read(c, job, sql, columns, TRY_ROWS, null, true, new Runner.Stop());
            Matching.Prepared p = new Matching.Prepared(m, columns, read.rows());
            Map<String, List<Integer>> blocks = Matching.blocks(m, columns, read.rows());
            List<Matching.Pair> all = new ArrayList<>();
            long compared = 0;
            for (List<Integer> b : blocks.values()) {
                if (b.size() > RunService.limits(settings).blockRows()) continue;
                for (int x = 0; x < b.size(); x++) {
                    for (int y = x + 1; y < b.size(); y++) all.add(p.compare(b.get(x), b.get(y)));
                }
                compared += (long) b.size() * (b.size() - 1) / 2;
            }
            List<Matching.Pair> matched = all.stream().filter(x -> x.rule() >= 0).toList();
            List<Matching.Group> groups = Matching.groups(read.rows().size(), matched);
            double lowest = m.rules().stream().mapToDouble(Analyses.Rule::threshold).min().orElse(0.85);
            // the pairs worth a look: matched ones and those a little below the threshold, closest to it first
            List<Matching.Pair> shown = all.stream().filter(x -> x.rule() >= 0 || x.score() >= lowest - 0.15)
                    .sorted(Comparator.comparingDouble((Matching.Pair x) -> Math.abs(x.score() - lowest))).limit(TRY_PAIRS).toList();
            List<String> shownColumns = new ArrayList<>(m.keyColumns());
            m.rules().forEach(r -> r.columns().forEach(x -> {
                if (!shownColumns.contains(x.column())) shownColumns.add(x.column());
            }));
            List<TryPair> pairs = new ArrayList<>();
            for (Matching.Pair x : shown) {
                List<List<Double>> sims = new ArrayList<>();
                for (int r = 0; r < m.rules().size(); r++) {
                    List<Double> l = new ArrayList<>();
                    for (double d : p.similarities(r, x.a(), x.b())) l.add(Math.round(d * 10000) / 10000.0);
                    sims.add(l);
                }
                int rule = x.rule() >= 0 ? x.rule() : best(p, m, x.a(), x.b());
                pairs.add(new TryPair(values(shownColumns, columns, read.rows().get(x.a())), values(shownColumns, columns, read.rows().get(x.b())),
                        Math.round(x.score() * 10000) / 10000.0, m.rules().get(rule).name(), x.rule() >= 0, x.confident(), sims));
            }
            int review = (int) matched.stream().filter(x -> !x.confident()).count();
            return new TryResult(read.rows().size(), compared, matched.size(), review, groups.size(), shownColumns, pairs);
        });
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("table", (body.container() == null ? "" : body.container() + ".") + body.table());
        details.put("rows", result.rows());
        details.put("pairs", result.pairs().size());
        audit.record("match.tried", Audit.Target.of("connection", body.connectionId(), s.name()).inProject(projectId), details);
        return result;
    }

    private static int best(Matching.Prepared p, Analyses.Match m, int a, int b) {
        int best = 0;
        double score = -1;
        for (int r = 0; r < m.rules().size(); r++) {
            double s = p.score(r, a, b);
            if (s > score) {
                score = s;
                best = r;
            }
        }
        return best;
    }

    private static Map<String, String> values(List<String> shown, List<String> columns, String[] row) {
        Map<String, String> out = new LinkedHashMap<>();
        for (String c : shown) out.put(c, row[columns.indexOf(c)]);
        return out;
    }

    // ------------------------------------------------------------------------------------------------- after a run

    @GetMapping("/api/projects/{projectId}/runs/{runId}/groups")
    public Runs.GroupPage groups(@PathVariable long projectId, @PathVariable long runId, @RequestParam(defaultValue = "false") boolean review,
            @RequestParam(required = false) String key, @RequestParam(defaultValue = "0") int offset, @RequestParam(defaultValue = "50") int limit,
            Principal principal) {
        access.member(projectId, principal);
        run(projectId, runId);
        return runs.groups(runId, review, key, Math.max(0, offset), Math.max(1, Math.min(limit, 5000)));
    }

    @PostMapping("/api/projects/{projectId}/runs/{runId}/groups/{no}/rows")
    public GroupRows groupRows(@PathVariable long projectId, @PathVariable long runId, @PathVariable int no, Principal principal) {
        access.steward(projectId, principal);
        Runs.Run r = run(projectId, runId);
        Analyses.Analysis a = analyses.find(projectId, r.analysisId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such analysis."));
        Analyses.Definition d = analyses.version(a.id(), r.version()).orElse(a.definition());
        Analyses.Match m = d.match();
        if (m == null) throw new IllegalArgumentException("Not a match analysis.");
        if (m.keyColumns().isEmpty()) throw new IllegalArgumentException("The analysis has no key columns: its groups' rows can't be fetched.");
        Runs.GroupRow g = runs.group(runId, no).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such group."));
        Source s = source(projectId, a.connectionId(), a.containerKind(), a.container(), a.table(), d);
        GroupRows rows = s.with((c, job, sql) -> fetch(c, job, sql, m, g));
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("run", runId);
        details.put("group", no);
        details.put("rows", rows.rows().size());
        audit.record("rows.viewed", Audit.Target.of("analysis", a.id(), a.name()).inProject(projectId), details);
        return rows;
    }

    /** The group's rows by key (at most 100), in the group's order; its pairs with the columns that differ; the master. */
    private static GroupRows fetch(Connection c, Runner.Job job, LocalRunner.Sql sql, Analyses.Match m, Runs.GroupRow g) throws SQLException {
        List<List<String>> keys = g.keys().subList(0, Math.min(g.keys().size(), Drill.ROWS));
        List<String> or = new ArrayList<>();
        for (List<String> key : keys) {
            List<String> and = new ArrayList<>();
            for (int k = 0; k < m.keyColumns().size(); k++) {
                String v = key.get(k);
                and.add(sql.q(m.keyColumns().get(k)) + (v == null ? " IS NULL" : " = '" + v.replace("'", "''") + "'"));
            }
            or.add("(" + String.join(" AND ", and) + ")");
        }
        String text = "SELECT * FROM " + sql.table + " WHERE " + String.join(" OR ", or);
        List<String> names = new ArrayList<>();
        Map<String, List<String>> byKey = new HashMap<>();
        try (Statement st = c.createStatement()) {
            try {
                st.setQueryTimeout(job.queryTimeoutSeconds());
            } catch (SQLException e) {
                // no query timeout with this driver
            }
            st.setMaxRows(keys.size() * 2);
            try (ResultSet rs = st.executeQuery(text)) {
                ResultSetMetaData md = rs.getMetaData();
                for (int k = 1; k <= md.getColumnCount(); k++) names.add(md.getColumnLabel(k));
                List<Integer> keyAt = m.keyColumns().stream().map(k -> indexOf(names, k)).toList();
                while (rs.next()) {
                    List<String> row = new ArrayList<>();
                    for (int k = 1; k <= names.size(); k++) row.add(LocalRunner.value(rs.getObject(k), null));
                    List<String> key = keyAt.stream().map(at -> at < 0 ? null : row.get(at)).toList();
                    byKey.putIfAbsent(String.valueOf(key), row);
                }
            }
        }
        List<List<String>> rows = new ArrayList<>();
        for (List<String> key : keys) rows.add(byKey.get(String.valueOf(key)));
        // master: the most complete row, then the most recent by the date column, then the first
        int dateAt = m.dateColumn() == null ? -1 : indexOf(names, m.dateColumn());
        int master = -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i) == null) continue;
            if (master < 0 || better(rows.get(i), rows.get(master), dateAt)) master = i;
        }
        List<PairView> pairs = new ArrayList<>();
        for (Runs.GroupPair p : g.pairs()) {
            if (p.a() >= rows.size() || p.b() >= rows.size()) continue;
            Analyses.Rule rule = m.rules().get(Math.min(p.rule(), m.rules().size() - 1));
            List<String> differs = new ArrayList<>();
            List<String> x = rows.get(p.a()), y = rows.get(p.b());
            if (x != null && y != null) {
                for (Analyses.RuleColumn rc : rule.columns()) {
                    int at = indexOf(names, rc.column());
                    if (at < 0) continue;
                    String u = MatchFunctions.prepare(rc.function(), x.get(at)), v = MatchFunctions.prepare(rc.function(), y.get(at));
                    double sim = u == null || v == null ? (u == null && v == null ? 1 : 0) : MatchFunctions.similarity(rc.function(), u, v);
                    if (sim < 1) differs.add(rc.column());
                }
            }
            pairs.add(new PairView(p.a(), p.b(), p.score(), rule.name(), p.confident(), differs));
        }
        long missing = rows.stream().filter(java.util.Objects::isNull).count();
        String note = (g.size() > keys.size() ? "The first " + keys.size() + " of the group's " + g.size() + " rows. " : "")
                + (missing > 0 ? missing + " row" + (missing == 1 ? " is" : "s are") + " no longer in the table (changed or deleted since the run)." : "");
        return new GroupRows(text, names, rows, master, pairs, note.isBlank() ? null : note.strip());
    }

    private static boolean better(List<String> a, List<String> b, int dateAt) {
        long fa = a.stream().filter(v -> v != null && !v.isBlank()).count();
        long fb = b.stream().filter(v -> v != null && !v.isBlank()).count();
        if (fa != fb) return fa > fb;
        if (dateAt < 0) return false;
        String da = a.get(dateAt), db = b.get(dateAt);
        return da != null && (db == null || da.compareTo(db) > 0);
    }

    private static int indexOf(List<String> names, String column) {
        for (int k = 0; k < names.size(); k++) if (names.get(k).equalsIgnoreCase(column)) return k;
        return -1;
    }

    // --------------------------------------------------------------------------------------------------- helpers

    interface Work<T> {
        T run(Connection c, Runner.Job job, LocalRunner.Sql sql) throws SQLException;
    }

    /** A table of a connection, to read from. */
    final class Source {
        final String name;
        final Jdbc.Target target;
        final Runner.Job job;

        Source(Connections.Stored s, String containerKind, String container, String table, Analyses.Definition d) {
            this.name = s.name();
            this.target = new Jdbc.Target(s.url(), s.driver(), s.driverClass(), s.username(), secrets.decrypt(s.passwordEnc()), s.schema());
            this.job = new Runner.Job(0, target, s.flavour(), containerKind, container, table, d, 1,
                    Math.max(1, settings.number("queryTimeoutMinutes")) * 60, Map.of());
        }

        String name() {
            return name;
        }

        <T> T with(Work<T> w) {
            try (Connection c = jdbc.open(target)) {
                DatabaseMetaData md = c.getMetaData();
                LocalRunner.Sql sql = new LocalRunner.Sql(job, LocalRunner.quote(md), LocalRunner.version(md));
                return w.run(c, job, sql);
            } catch (SQLException e) {
                throw new Jdbc.SourceError(Jdbc.sqlMessage(e));
            }
        }
    }

    private Source source(long projectId, Analyses.Body b) {
        if (b.connectionId() == null) throw new IllegalArgumentException("Choose a connection.");
        if (Analyses.trim(b.table()) == null) throw new IllegalArgumentException("Choose a table.");
        String kind = b.containerKind() == null ? "none" : b.containerKind();
        // checked as a saved analysis would be (row filter, rules)
        Analyses.Definition d = Analyses.definition(new Analyses.Body("x", "", "match", b.connectionId(), kind, b.container(), b.table(), List.of(),
                b.rowFilter(), null, null, null, b.match()), 20);
        return source(projectId, b.connectionId(), kind, "none".equals(kind) ? null : b.container(), b.table(), d);
    }

    private Source source(long projectId, long connectionId, String containerKind, String container, String table, Analyses.Definition d) {
        Connections.Stored s = connections.find(projectId, connectionId)
                .orElseThrow(() -> new IllegalArgumentException("The project has no such connection."));
        return new Source(s, containerKind, container, table, d);
    }

    private Runs.Run run(long projectId, long runId) {
        return runs.find(projectId, runId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "There is no such run."));
    }
}
