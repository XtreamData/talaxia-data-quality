-- Talaxia Data Quality 0.2.0: column analyses, their versions, runs and results.
-- DQ keeps figures, not data: one value per column and indicator, and the top values of frequency tables.

-- A column analysis: a table of a connection, its columns and their indicators (definition, JSON), its options.
CREATE TABLE analyses (
    id             INTEGER PRIMARY KEY,
    project_id     INTEGER NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    name           TEXT    NOT NULL COLLATE NOCASE,
    folder         TEXT    NOT NULL DEFAULT '',
    connection_id  INTEGER NOT NULL REFERENCES connections (id),
    container_kind TEXT    NOT NULL CHECK (container_kind IN ('schema', 'catalog', 'none')),
    container      TEXT,
    table_name     TEXT    NOT NULL,
    definition     TEXT    NOT NULL,
    version        INTEGER NOT NULL DEFAULT 1,
    created_at     TEXT    NOT NULL,
    created_by     TEXT    NOT NULL,
    updated_at     TEXT    NOT NULL,
    updated_by     TEXT    NOT NULL,
    UNIQUE (project_id, name)
);

-- every version of an analysis, as it was saved (a run names the version it ran)
CREATE TABLE analysis_versions (
    analysis_id    INTEGER NOT NULL REFERENCES analyses (id) ON DELETE CASCADE,
    version        INTEGER NOT NULL,
    connection_id  INTEGER NOT NULL,
    container_kind TEXT    NOT NULL,
    container      TEXT,
    table_name     TEXT    NOT NULL,
    definition     TEXT    NOT NULL,
    saved_at       TEXT    NOT NULL,
    saved_by       TEXT    NOT NULL,
    PRIMARY KEY (analysis_id, version)
);

-- QUEUED, RUNNING, then SUCCEEDED, FAILED (one indicator or more failed, or the run) or STOPPED
CREATE TABLE runs (
    id                INTEGER PRIMARY KEY,
    analysis_id       INTEGER NOT NULL REFERENCES analyses (id) ON DELETE CASCADE,
    project_id        INTEGER NOT NULL,
    version           INTEGER NOT NULL,
    status            TEXT    NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'SUCCEEDED', 'FAILED', 'STOPPED')),
    started_by        TEXT    NOT NULL,
    queued_at         TEXT    NOT NULL,
    started_at        TEXT,
    ended_at          TEXT,
    connection_name   TEXT    NOT NULL,
    flavour           TEXT    NOT NULL,
    product           TEXT,
    row_filter        TEXT,
    row_count         INTEGER,
    score             REAL,
    queries_total     INTEGER NOT NULL DEFAULT 0,
    queries_done      INTEGER NOT NULL DEFAULT 0,
    queries_failed    INTEGER NOT NULL DEFAULT 0,
    message           TEXT,
    stopped_by        TEXT
);
CREATE INDEX runs_analysis ON runs (analysis_id, id);
CREATE INDEX runs_status ON runs (status);

-- one figure per column and indicator ('' column: the table, for the row count), with the SQL that gave it
CREATE TABLE run_results (
    run_id      INTEGER NOT NULL REFERENCES runs (id) ON DELETE CASCADE,
    column_name TEXT    NOT NULL,
    indicator   TEXT    NOT NULL,
    value       TEXT,
    ok          INTEGER NOT NULL,
    error       TEXT,
    sql_text    TEXT,
    millis      INTEGER,
    PRIMARY KEY (run_id, column_name, indicator)
);

-- the values of frequency tables, at most the analysis's "values kept" each; hidden: Counts only (no value kept)
CREATE TABLE run_values (
    run_id      INTEGER NOT NULL REFERENCES runs (id) ON DELETE CASCADE,
    column_name TEXT    NOT NULL,
    indicator   TEXT    NOT NULL,
    position    INTEGER NOT NULL,
    value       TEXT,
    is_null     INTEGER NOT NULL DEFAULT 0,
    hidden      INTEGER NOT NULL DEFAULT 0,
    count       INTEGER NOT NULL,
    PRIMARY KEY (run_id, column_name, indicator, position)
);
