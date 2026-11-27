package org.talaxia.dq.analyses;

import java.sql.Statement;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.talaxia.dq.connections.Jdbc;

/**
 * Runs an analysis's queries against its source database. In stage 1 the Data Quality server runs them itself
 * ({@link LocalRunner}); a later release can hand the same job to DQ-only Job Engines, for databases the server can't
 * reach, without changing analyses or results.
 */
public interface Runner {

    /**
     * What to run. containerKind: schema, catalog or none; parallel: queries at a time; queryTimeoutSeconds: each query's
     * limit. targetB, flavourB: the connection of a redundancy analysis's table B when it is another connection (else
     * null: B is read through the analysis's own connection).
     */
    record Job(long runId, Jdbc.Target target, String flavour, String containerKind, String container, String table, Analyses.Definition definition,
            int parallel, int queryTimeoutSeconds, java.util.Map<String, Patterns.Pattern> patterns, Jdbc.Target targetB, String flavourB,
            MatchLimits limits, RulesRun.Context rules) {
        Job(long runId, Jdbc.Target target, String flavour, String containerKind, String container, String table, Analyses.Definition definition,
                int parallel, int queryTimeoutSeconds, java.util.Map<String, Patterns.Pattern> patterns) {
            this(runId, target, flavour, containerKind, container, table, definition, parallel, queryTimeoutSeconds, patterns, null, null, MatchLimits.DEFAULT,
                    null);
        }

        Job(long runId, Jdbc.Target target, String flavour, String containerKind, String container, String table, Analyses.Definition definition,
                int parallel, int queryTimeoutSeconds, java.util.Map<String, Patterns.Pattern> patterns, Jdbc.Target targetB, String flavourB) {
            this(runId, target, flavour, containerKind, container, table, definition, parallel, queryTimeoutSeconds, patterns, targetB, flavourB,
                    MatchLimits.DEFAULT, null);
        }

        Job(long runId, Jdbc.Target target, String flavour, String containerKind, String container, String table, Analyses.Definition definition,
                int parallel, int queryTimeoutSeconds, java.util.Map<String, Patterns.Pattern> patterns, Jdbc.Target targetB, String flavourB,
                MatchLimits limits) {
            this(runId, target, flavour, containerKind, container, table, definition, parallel, queryTimeoutSeconds, patterns, targetB, flavourB, limits,
                    null);
        }
    }

    /** A match run's limits: rows read at most (never above 200,000), rows per block at most. */
    record MatchLimits(int rows, int blockRows) {
        static final MatchLimits DEFAULT = new MatchLimits(200_000, 1000);
    }

    /** What the runner reports, as it goes. */
    interface Listener {
        /** Connected: the database's product and version, and how many queries the run makes. */
        void started(String product, int queries);

        void rowCount(long rows);

        /** A figure (with a frequency table's values), saved at once so results fill in while the run goes on. */
        void result(Runs.Result result, List<Runs.Value> values);

        /** A query has finished. */
        void progress(boolean ok);

        /** A match run's groups, saved at the end. */
        default void groups(List<Runs.GroupRow> groups) {
        }
    }

    /** Stopping a run: the statements under way are cancelled, the ones not started are not run. */
    final class Stop {
        private volatile boolean stopped;
        private final Set<Statement> running = ConcurrentHashMap.newKeySet();

        public boolean stopped() {
            return stopped;
        }

        public void stop() {
            stopped = true;
            for (Statement s : running) {
                try {
                    s.cancel();
                } catch (Exception e) {
                    // the statement has ended, or the driver cannot cancel: its query timeout ends it
                }
            }
        }

        void add(Statement s) {
            running.add(s);
            if (stopped) stop();
        }

        void remove(Statement s) {
            running.remove(s);
        }
    }

    /** Runs the job; returns when every query has finished or the run was stopped. Throws when the database can't be reached. */
    void run(Job job, Listener listener, Stop stop);
}
