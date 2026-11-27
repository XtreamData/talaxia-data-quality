package org.talaxia.dq.analyses;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.talaxia.dq.Times;
import org.talaxia.dq.connections.Connections;
import org.talaxia.dq.connections.Jdbc;
import org.talaxia.dq.connections.Secrets;
import org.talaxia.dq.settings.Settings;

import jakarta.annotation.PreDestroy;

/**
 * Starts, queues and stops runs. One run per analysis at a time; at most Settings' "runs at once" on the server (more
 * wait their turn); each run within its time limit, each query within the query timeout.
 */
@Service
public class RunService {
    private static final Logger log = LoggerFactory.getLogger(RunService.class);

    private final Runs runs;
    private final Analyses analyses;
    private final Connections connections;
    private final Secrets secrets;
    private final Settings settings;
    private final Runner runner;
    private final Patterns patterns;
    private final Rules rules;
    private final Map<Long, Runner.Stop> running = new ConcurrentHashMap<>();
    private final Map<Long, String> timedOut = new ConcurrentHashMap<>();
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "run-timer");
        t.setDaemon(true);
        return t;
    });

    public RunService(Runs runs, Analyses analyses, Connections connections, Secrets secrets, Settings settings, Runner runner, Patterns patterns,
            Rules rules) {
        this.rules = rules;
        this.patterns = patterns;
        this.runs = runs;
        this.analyses = analyses;
        this.connections = connections;
        this.secrets = secrets;
        this.settings = settings;
        this.runner = runner;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void ready() {
        int n = runs.abandoned();
        if (n > 0) log.info("{} run(s) left unfinished when the server stopped are marked failed.", n);
    }

    @PreDestroy
    void shutdown() {
        running.values().forEach(Runner.Stop::stop);
        timer.shutdownNow();
    }

    /** Queues a run of the analysis's current version; throws when one is already queued or running. */
    public Runs.Run start(Analyses.Analysis a, String by) {
        Connections.Stored c = connections.find(a.projectId(), a.connectionId())
                .orElseThrow(() -> new IllegalStateException("The analysis's connection is gone."));
        Runs.Run r = runs.queue(a, c.name(), c.flavour(), by);
        if (r == null) throw new IllegalStateException("The analysis is already running: one run at a time.");
        pump();
        return runs.find(r.id()).orElse(r);
    }

    /** Stops a queued or running run. */
    public Runs.Run stop(Runs.Run r, String by) {
        if (!r.status().active()) return r;
        Runner.Stop s = running.get(r.id());
        if (s != null) {
            timedOut.putIfAbsent(r.id(), "stop:" + by);
            s.stop();
        } else if (r.status() == Runs.Status.QUEUED) {
            runs.ended(r.id(), Runs.Status.STOPPED, "Stopped before it started.", null, by);
        }
        return runs.find(r.id()).orElse(r);
    }

    /** Starts waiting runs while the server has room. */
    private synchronized void pump() {
        int limit = Math.max(1, settings.number("runsAtOnce"));
        for (Runs.Run r : runs.waiting()) {
            if (running.size() >= limit) return;
            if (running.containsKey(r.id())) continue;
            Runner.Stop stop = new Runner.Stop();
            running.put(r.id(), stop);
            Thread.ofVirtual().name("run-" + r.id()).start(() -> execute(r, stop));
        }
    }

    private void execute(Runs.Run r, Runner.Stop stop) {
        ScheduledFuture<?> limit = null;
        try {
            Analyses.Analysis a = analyses.find(r.projectId(), r.analysisId()).orElseThrow(() -> new IllegalStateException("The analysis is gone."));
            Analyses.Definition d = analyses.version(a.id(), r.version()).orElse(a.definition());
            Connections.Stored c = connections.find(a.projectId(), a.connectionId()).orElseThrow(() -> new IllegalStateException("The connection is gone."));
            Jdbc.Target target = new Jdbc.Target(c.url(), c.driver(), c.driverClass(), c.username(), secrets.decrypt(c.passwordEnc()), c.schema());
            int minutes = Math.max(1, settings.number("runTimeLimitMinutes"));
            limit = timer.schedule(() -> {
                timedOut.putIfAbsent(r.id(), "limit");
                stop.stop();
            }, minutes, TimeUnit.MINUTES);
            Map<String, Patterns.Pattern> used = new java.util.LinkedHashMap<>();
            for (Analyses.ColumnDef col : d.columns()) {
                for (String ref : col.patternRefs()) patterns.find(a.projectId(), ref).ifPresent(p -> used.put(ref, p));
            }
            Jdbc.Target targetB = null;
            String flavourB = null;
            if (d.redundancy() != null && d.redundancy().connectionId() != a.connectionId()) {
                Connections.Stored cb = connections.find(a.projectId(), d.redundancy().connectionId())
                        .orElseThrow(() -> new IllegalStateException("The connection of table B is gone."));
                targetB = new Jdbc.Target(cb.url(), cb.driver(), cb.driverClass(), cb.username(), secrets.decrypt(cb.passwordEnc()), cb.schema());
                flavourB = cb.flavour();
            }
            Runner.Job job = new Runner.Job(r.id(), target, c.flavour(), a.containerKind(), a.container(), a.table(), d,
                    Math.max(1, settings.number("queriesPerAnalysis")), Math.max(1, settings.number("queryTimeoutMinutes")) * 60, used, targetB, flavourB, limits(settings),
                    d.rules() == null ? null : context(a.projectId(), a.connectionId(), d.rules()));
            runner.run(job, new Runner.Listener() {
                @Override
                public void started(String product, int queries) {
                    runs.started(r.id(), product, queries);
                }

                @Override
                public void rowCount(long rows) {
                    runs.rowCount(r.id(), rows);
                }

                @Override
                public void result(Runs.Result result, List<Runs.Value> values) {
                    runs.result(r.id(), result, values);
                }

                @Override
                public void progress(boolean ok) {
                    runs.progress(r.id(), ok);
                }

                @Override
                public void groups(List<Runs.GroupRow> groups) {
                    runs.groups(r.id(), groups);
                }
            }, stop);
            Runs.Run now = runs.find(r.id()).orElseThrow();
            String why = timedOut.get(r.id());
            Double score = scores(d, now.rowCount(), runs.results(r.id())).get("");
            if (why != null && why.startsWith("stop:")) {
                runs.ended(r.id(), Runs.Status.STOPPED, "Stopped by " + why.substring(5) + ".", score, why.substring(5));
            } else if (why != null) {
                runs.ended(r.id(), Runs.Status.FAILED, "The run took longer than its time limit (" + minutes + " min) and was stopped.", score, null);
            } else {
                long failed = runs.results(r.id()).stream().filter(x -> !x.ok()).count();
                if (failed > 0) runs.ended(r.id(), Runs.Status.FAILED, failed + " indicator" + (failed == 1 ? "" : "s") + " failed.", score, null);
                else runs.ended(r.id(), Runs.Status.SUCCEEDED, null, score, null);
            }
        } catch (RuntimeException e) {
            String why = timedOut.get(r.id());
            if (why != null && why.startsWith("stop:")) runs.ended(r.id(), Runs.Status.STOPPED, "Stopped by " + why.substring(5) + ".", null, why.substring(5));
            else runs.ended(r.id(), Runs.Status.FAILED, e.getMessage() == null ? e.toString() : e.getMessage(), null, null);
            if (!(e instanceof Jdbc.SourceError)) log.warn("Run {} failed", r.id(), e);
        } finally {
            if (limit != null) limit.cancel(false);
            running.remove(r.id());
            timedOut.remove(r.id());
            pump();
        }
    }

    /** The rules of a table analysis, as they are now, and the connections their joins reach beyond the analysis's own. */
    RulesRun.Context context(long projectId, long connectionId, Analyses.RuleSet set) {
        List<Rules.Rule> list = new java.util.ArrayList<>();
        Map<Long, Jdbc.Target> others = new LinkedHashMap<>();
        for (String ref : set.refs()) {
            Rules.Rule r = rules.find(projectId, ref).orElseThrow(() -> new IllegalStateException("The rule " + ref + " is gone from the library."));
            list.add(r);
            Long other = r.join() == null ? null : r.join().connectionId();
            if (other != null && other != connectionId && !others.containsKey(other)) {
                Connections.Stored c = connections.find(projectId, other)
                        .orElseThrow(() -> new IllegalStateException("The connection of rule " + r.name() + "'s join is gone."));
                others.put(other, new Jdbc.Target(c.url(), c.driver(), c.driverClass(), c.username(), secrets.decrypt(c.passwordEnc()), c.schema()));
            }
        }
        return new RulesRun.Context(List.copyOf(list), others);
    }

    /** A match run's limits, from Settings: never above 200,000 rows. */
    static Runner.MatchLimits limits(Settings settings) {
        return new Runner.MatchLimits(Math.min(200_000, Math.max(1000, settings.number("matchRows"))), Math.max(50, settings.number("matchBlockRows")));
    }

    /**
     * The scores of a run, by kind. Redundancy: the share of A's rows whose key B has (B's rows in A when only that
     * direction runs; the other direction is informational). Functional dependency: each dependency's strength, and their
     * mean. Column analysis: below.
     */
    public static Map<String, Double> scores(Analyses.Definition d, Long rows, List<Runs.Result> results) {
        String kind = Analyses.Definition.kindOf(d);
        if ("column".equals(kind)) return scores(rows, results);
        Map<String, Double> out = new LinkedHashMap<>();
        Map<String, String> f = new LinkedHashMap<>();
        for (Runs.Result r : results) {
            if (r.ok() && r.value() != null) f.put(r.column() + "\u0000" + r.indicator(), r.value());
        }
        if ("correlation".equals(kind)) return out; // a correlation describes: no score
        if ("rules".equals(kind)) {
            String all = f.get("\u0000rules:allMet");
            if (rows != null && rows > 0) {
                for (String ref : d.rules().refs()) {
                    String rr = f.get(ref + "\u0000rule:rows");
                    String met = f.get(ref + "\u0000rule:met");
                    if (rr != null && met != null && Long.parseLong(rr) > 0) out.put(ref, 100.0 * Long.parseLong(met) / Long.parseLong(rr));
                }
                if (all != null) out.put("", 100.0 * Long.parseLong(all) / rows);
            }
            return out;
        }
        if ("match".equals(kind)) {
            String read = f.get("\u0000match:rowsRead");
            String grouped = f.get("\u0000match:rowsInGroups");
            if (read != null && grouped != null && Long.parseLong(read) > 0) {
                out.put("", 100.0 * (Long.parseLong(read) - Long.parseLong(grouped)) / Long.parseLong(read));
            }
            return out;
        }
        if ("redundancy".equals(kind)) {
            for (String dir : List.of("ab", "ba")) {
                String total = f.get("\u0000red:" + dir + ":rows");
                String found = f.get("\u0000red:" + dir + ":found");
                if (total == null || found == null) continue;
                long t = Long.parseLong(total);
                if (t > 0) out.put(dir, 100.0 * Long.parseLong(found) / t);
            }
            String main = d.redundancy().ab() ? "ab" : "ba";
            if (out.containsKey(main)) out.put("", out.get(main));
            return out;
        }
        double sum = 0;
        int n = 0;
        for (Analyses.Pair p : d.dependency().pairs()) {
            String v = f.get(p.key() + "\u0000fd:strength");
            if (v == null) continue;
            double x = Double.parseDouble(v);
            out.put(p.key(), x);
            sum += x;
            n++;
        }
        if (n > 0) out.put("", sum / n);
        return out;
    }

    /**
     * The score of a column analysis: the share of checked values that pass, in percent. A column is checked when its null count ran: its
     * values pass when not null, (text, with blank count) not blank, and match one of the column's patterns: a column's
     * patterns are alternatives (a national or an international phone number), so the values that match none are counted
     * as those of the pattern most values match. "" is the table's score.
     */
    public static Map<String, Double> scores(Long rows, List<Runs.Result> results) {
        Map<String, Double> out = new LinkedHashMap<>();
        if (rows == null || rows <= 0) return out;
        Map<String, long[]> bad = new LinkedHashMap<>();
        Map<String, Long> noMatch = new LinkedHashMap<>();
        for (Runs.Result r : results) {
            if (!r.ok() || r.value() == null) continue;
            if (r.indicator().startsWith("nomatch:")) {
                try {
                    noMatch.merge(r.column(), Long.parseLong(r.value()), Math::min);
                } catch (NumberFormatException e) {
                    // not a count
                }
                continue;
            }
            if (r.indicator().equals("nullCount") || r.indicator().equals("blankCount")) {
                long n;
                try {
                    n = Long.parseLong(r.value());
                } catch (NumberFormatException e) {
                    continue;
                }
                long[] b = bad.computeIfAbsent(r.column(), x -> new long[] {0, 0});
                b[0] += n;
                if (r.indicator().equals("nullCount")) b[1] = 1;
            }
        }
        long pass = 0;
        long checked = 0;
        for (Map.Entry<String, long[]> e : bad.entrySet()) {
            if (e.getValue()[1] == 0) continue; // no null count: not checked
            long p = Math.max(0, rows - e.getValue()[0] - noMatch.getOrDefault(e.getKey(), 0L));
            out.put(e.getKey(), 100.0 * p / rows);
            pass += p;
            checked += rows;
        }
        if (checked > 0) out.put("", 100.0 * pass / checked);
        return out;
    }

    /** Runs older than Settings' "keep runs for" are deleted each night. */
    @Scheduled(cron = "0 41 3 * * *")
    public void retention() {
        int days = settings.number("keepRunsDays");
        if (days <= 0) return;
        int n = runs.deleteBefore(Times.daysAgo(days));
        if (n > 0) log.info("{} run(s) older than {} days deleted.", n, days);
    }
}
