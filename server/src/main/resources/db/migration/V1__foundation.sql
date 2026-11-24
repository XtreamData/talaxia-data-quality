-- Talaxia Data Quality 0.1.0: users, projects and their members, connections, settings, the audit log.
-- Times are ISO-8601 text in UTC; flags are 0/1.

CREATE TABLE users (
    id            INTEGER PRIMARY KEY,
    username      TEXT    NOT NULL UNIQUE COLLATE NOCASE,
    display_name  TEXT    NOT NULL,
    email         TEXT,
    password_hash TEXT    NOT NULL,
    admin         INTEGER NOT NULL DEFAULT 0,
    enabled       INTEGER NOT NULL DEFAULT 1,
    -- grows at each change, so signed-in sessions see a disabled account or a changed role at once
    version       INTEGER NOT NULL DEFAULT 0,
    created_at    TEXT    NOT NULL,
    last_sign_in  TEXT
);

CREATE TABLE projects (
    id          INTEGER PRIMARY KEY,
    name        TEXT    NOT NULL UNIQUE COLLATE NOCASE,
    description TEXT,
    archived    INTEGER NOT NULL DEFAULT 0,
    created_at  TEXT    NOT NULL,
    created_by  TEXT    NOT NULL
);

-- one role per user and project: STEWARD (Data Steward) or VIEWER
CREATE TABLE project_members (
    project_id INTEGER NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    user_id    INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    role       TEXT    NOT NULL CHECK (role IN ('STEWARD', 'VIEWER')),
    added_at   TEXT    NOT NULL,
    added_by   TEXT    NOT NULL,
    PRIMARY KEY (project_id, user_id)
);

-- KNOWN: a database of the list (host, port, database); JDBC: a URL, a driver and its class. Both have a SQL flavour,
-- which picks the indicator SQL templates.
CREATE TABLE connections (
    id            INTEGER PRIMARY KEY,
    project_id    INTEGER NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    name          TEXT    NOT NULL COLLATE NOCASE,
    form          TEXT    NOT NULL CHECK (form IN ('KNOWN', 'JDBC')),
    database_type TEXT,
    host          TEXT,
    port          INTEGER,
    database_name TEXT,
    schema_name   TEXT,
    url           TEXT,
    driver        TEXT    NOT NULL,
    driver_class  TEXT    NOT NULL,
    flavour       TEXT    NOT NULL,
    username      TEXT,
    password_enc  TEXT,
    label         TEXT,
    created_at    TEXT    NOT NULL,
    created_by    TEXT    NOT NULL,
    updated_at    TEXT    NOT NULL,
    updated_by    TEXT    NOT NULL,
    tested_at     TEXT,
    test_ok       INTEGER,
    test_message  TEXT,
    UNIQUE (project_id, name)
);

CREATE TABLE settings (
    key   TEXT PRIMARY KEY,
    value TEXT NOT NULL
);

CREATE TABLE audit_events (
    id          INTEGER PRIMARY KEY,
    at          TEXT    NOT NULL,
    username    TEXT,
    action      TEXT    NOT NULL,
    ok          INTEGER NOT NULL,
    project_id  INTEGER,
    target_type TEXT,
    target_id   TEXT,
    target_name TEXT,
    details     TEXT,
    ip          TEXT
);
CREATE INDEX audit_events_at ON audit_events (at);
