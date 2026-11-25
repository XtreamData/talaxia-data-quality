-- Talaxia Data Quality 0.3.0: a project's own patterns (the system patterns are read from the bundled library).
-- kind: REGEX (a regular expression) or SQL (a SQL LIKE pattern); expressions: JSON {language: expression}, "SQL"
-- being the generic one, the others for one database (as in the library: Oracle, MySQL, PostgreSQL, Java ...).
CREATE TABLE patterns (
    id          INTEGER PRIMARY KEY,
    project_id  INTEGER NOT NULL REFERENCES projects (id) ON DELETE CASCADE,
    name        TEXT    NOT NULL COLLATE NOCASE,
    folder      TEXT    NOT NULL DEFAULT '',
    kind        TEXT    NOT NULL CHECK (kind IN ('REGEX', 'SQL')),
    description TEXT,
    expressions TEXT    NOT NULL,
    copied_from TEXT,
    created_at  TEXT    NOT NULL,
    created_by  TEXT    NOT NULL,
    updated_at  TEXT    NOT NULL,
    updated_by  TEXT    NOT NULL,
    UNIQUE (project_id, name)
);
