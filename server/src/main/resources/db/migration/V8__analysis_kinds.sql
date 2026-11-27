-- Talaxia Data Quality 0.7.0: the table analysis ("rules") is a new kind. V4 limited analyses.kind with a CHECK, which
-- SQLite can't change in place: the table is rebuilt without it (the server checks the kind). Foreign keys are off while
-- the old table is replaced, so its versions and runs (ON DELETE CASCADE) stay; this script runs outside a transaction
-- for that (V8__analysis_kinds.sql.conf) and checks the keys before it ends.
PRAGMA foreign_keys = OFF;

SAVEPOINT rebuild;
CREATE TABLE analyses_new (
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
    kind           TEXT    NOT NULL DEFAULT 'column',
    UNIQUE (project_id, name)
);
INSERT INTO analyses_new (id, project_id, name, folder, connection_id, container_kind, container, table_name, definition, version, created_at,
    created_by, updated_at, updated_by, kind)
SELECT id, project_id, name, folder, connection_id, container_kind, container, table_name, definition, version, created_at, created_by, updated_at,
    updated_by, kind FROM analyses;
DROP TABLE analyses;
ALTER TABLE analyses_new RENAME TO analyses;
RELEASE rebuild;

PRAGMA foreign_keys = ON;
PRAGMA foreign_key_check;
