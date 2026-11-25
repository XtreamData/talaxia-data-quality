package org.talaxia.dq.analyses;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.talaxia.dq.Times;

/** Runs of analyses and what they found: figures, and the top values of frequency tables. */
@Service
public class Runs {

    public enum Status {
        QUEUED, RUNNING, SUCCEEDED, FAILED, STOPPED;

        public boolean active() {
            return this == QUEUED || this == RUNNING;
        }
    }

    public record Run(long id, long analysisId, long projectId, int version, Status status, String startedBy, String queuedAt, String startedAt,
            String endedAt, String connectionName, String flavour, String product, String rowFilter, Long rowCount, Double score, int queriesTotal,
            int queriesDone, int queriesFailed, String message, String stoppedBy) {
        public Long millis() {
            if (startedAt == null) return null;
            java.time.Instant end = endedAt == null ? java.time.Instant.now() : java.time.Instant.parse(endedAt);
            return java.time.Duration.between(java.time.Instant.parse(startedAt), end).toMillis();
        }
    }

    /** A figure: '' column for the table's row count. */
    public record Result(String column, String indicator, String value, boolean ok, String error, String sql, Long millis) {
    }

    /** A value of a frequency table; value null with isNull false and hidden true: Counts only. */
    public record Value(String value, boolean isNull, boolean hidden, long count) {
    }

    static final RowMapper<Run> ROW = (rs, n) -> new Run(rs.getLong("id"), rs.getLong("analysis_id"), rs.getLong("project_id"), rs.getInt("version"),
            Status.valueOf(rs.getString("status")), rs.getString("started_by"), rs.getString("queued_at"), rs.getString("started_at"),
            rs.getString("ended_at"), rs.getString("connection_name"), rs.getString("flavour"), rs.getString("product"), rs.getString("row_filter"),
            rs.getObject("row_count") == null ? null : rs.getLong("row_count"), rs.getObject("score") == null ? null : rs.getDouble("score"),
            rs.getInt("queries_total"), rs.getInt("queries_done"), rs.getInt("queries_failed"), rs.getString("message"), rs.getString("stopped_by"));

    private final JdbcClient db;

    public Runs(JdbcClient db) {
        this.db = db;
    }

    /** A new run, queued; null when the analysis already has one queued or running. */
    @Transactional
    public Run queue(Analyses.Analysis a, String connectionName, String flavour, String by) {
        if (active(a.id()).isPresent()) return null;
        db.sql("""
                INSERT INTO runs (analysis_id, project_id, version, status, started_by, queued_at, connection_name, flavour, row_filter)
                VALUES (?, ?, ?, 'QUEUED', ?, ?, ?, ?, ?)""")
                .params(a.id(), a.projectId(), a.version(), by, Times.now(), connectionName, flavour, a.definition().rowFilter()).update();
        long id = db.sql("SELECT max(id) FROM runs WHERE analysis_id = ?").param(a.id()).query(Long.class).single();
        return find(id).orElseThrow();
    }

    public Optional<Run> active(long analysisId) {
        return db.sql("SELECT * FROM runs WHERE analysis_id = ? AND status IN ('QUEUED', 'RUNNING') ORDER BY id DESC LIMIT 1").param(analysisId)
                .query(ROW).optional();
    }

    public Optional<Run> find(long id) {
        return db.sql("SELECT * FROM runs WHERE id = ?").param(id).query(ROW).optional();
    }

    public Optional<Run> find(long projectId, long id) {
        return db.sql("SELECT * FROM runs WHERE project_id = ? AND id = ?").params(projectId, id).query(ROW).optional();
    }

    /** An analysis's runs, newest first. */
    public List<Run> of(long analysisId, int limit) {
        return db.sql("SELECT * FROM runs WHERE analysis_id = ? ORDER BY id DESC LIMIT ?").params(analysisId, limit).query(ROW).list();
    }

    /** The last runs of every analysis of a project (newest first per analysis, at most n each). */
    public Map<Long, List<Run>> recent(long projectId, int n) {
        Map<Long, List<Run>> out = new LinkedHashMap<>();
        db.sql("""
                SELECT * FROM (SELECT r.*, row_number() OVER (PARTITION BY analysis_id ORDER BY id DESC) AS k FROM runs r WHERE project_id = ?)
                WHERE k <= ? ORDER BY analysis_id, id DESC""").params(projectId, n).query(ROW).list()
                .forEach(r -> out.computeIfAbsent(r.analysisId(), x -> new ArrayList<>()).add(r));
        return out;
    }

    public List<Run> waiting() {
        return db.sql("SELECT * FROM runs WHERE status = 'QUEUED' ORDER BY id").query(ROW).list();
    }

    public void started(long id, String product, int queries) {
        db.sql("UPDATE runs SET status = 'RUNNING', started_at = ?, product = ?, queries_total = ? WHERE id = ?")
                .params(Times.now(), product, queries, id).update();
    }

    public void rowCount(long id, long rows) {
        db.sql("UPDATE runs SET row_count = ? WHERE id = ?").params(rows, id).update();
    }

    /** A figure, and the run's progress. */
    @Transactional
    public void result(long runId, Result r, List<Value> values) {
        db.sql("""
                INSERT INTO run_results (run_id, column_name, indicator, value, ok, error, sql_text, millis) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (run_id, column_name, indicator) DO UPDATE SET value = excluded.value, ok = excluded.ok, error = excluded.error,
                    sql_text = excluded.sql_text, millis = excluded.millis""")
                .params(runId, r.column(), r.indicator(), r.value(), r.ok() ? 1 : 0, r.error(), r.sql(), r.millis()).update();
        if (values != null) {
            int k = 0;
            for (Value v : values) {
                db.sql("INSERT INTO run_values (run_id, column_name, indicator, position, value, is_null, hidden, count) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                        .params(runId, r.column(), r.indicator(), k++, v.value(), v.isNull() ? 1 : 0, v.hidden() ? 1 : 0, v.count()).update();
            }
        }
    }

    /** One query of the run has finished (its figures may be several, or none for a failed one). */
    public void progress(long runId, boolean ok) {
        db.sql("UPDATE runs SET queries_done = queries_done + 1, queries_failed = queries_failed + ? WHERE id = ?").params(ok ? 0 : 1, runId).update();
    }

    public void ended(long id, Status status, String message, Double score, String stoppedBy) {
        db.sql("UPDATE runs SET status = ?, ended_at = ?, message = ?, score = ?, stopped_by = COALESCE(?, stopped_by) WHERE id = ?")
                .params(status.name(), Times.now(), message, score, stoppedBy, id).update();
    }

    public List<Result> results(long runId) {
        return db.sql("SELECT * FROM run_results WHERE run_id = ? ORDER BY column_name, indicator").param(runId)
                .query((rs, n) -> new Result(rs.getString("column_name"), rs.getString("indicator"), rs.getString("value"), rs.getInt("ok") == 1,
                        rs.getString("error"), rs.getString("sql_text"), rs.getObject("millis") == null ? null : rs.getLong("millis")))
                .list();
    }

    /** column → indicator → values, in order. */
    public Map<String, Map<String, List<Value>>> values(long runId) {
        Map<String, Map<String, List<Value>>> out = new LinkedHashMap<>();
        db.sql("SELECT * FROM run_values WHERE run_id = ? ORDER BY column_name, indicator, position").param(runId).query((rs, n) -> {
            out.computeIfAbsent(rs.getString("column_name"), x -> new LinkedHashMap<>()).computeIfAbsent(rs.getString("indicator"), x -> new ArrayList<>())
                    .add(new Value(rs.getString("value"), rs.getInt("is_null") == 1, rs.getInt("hidden") == 1, rs.getLong("count")));
            return null;
        }).list();
        return out;
    }

    /** Runs the server left unfinished (it stopped during them). */
    public int abandoned() {
        return db.sql("UPDATE runs SET status = 'FAILED', ended_at = ?, message = 'The Data Quality server stopped during the run.' "
                + "WHERE status IN ('QUEUED', 'RUNNING')").param(Times.now()).update();
    }

    /** Deletes runs that ended before the given time; returns how many. */
    public int deleteBefore(String time) {
        return db.sql("DELETE FROM runs WHERE ended_at IS NOT NULL AND ended_at < ?").param(time).update();
    }

    public record Counts(long total, long succeeded, long failed, long running) {
    }

    /** The project's runs since a time. */
    public Counts since(long projectId, String time) {
        return db.sql("""
                SELECT count(*), sum(status = 'SUCCEEDED'), sum(status IN ('FAILED', 'STOPPED')), sum(status IN ('QUEUED', 'RUNNING'))
                FROM runs WHERE project_id = ? AND queued_at >= ?""").params(projectId, time)
                .query((rs, n) -> new Counts(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4))).single();
    }
}
