-- Talaxia Data Quality 0.7.0: business rules, as tdq-studio-se's DQ rules (WhereRule). A rule is a SQL condition that
-- every valid row meets, with a criticality (1 to 5), and an optional join to another table: of the same connection
-- (the condition may use both tables), or of another connection of the project (then only "a matching row exists").
-- project_id NULL: a rule of the installation, shared by every project and managed by administrators.
CREATE TABLE rules (
    id          INTEGER PRIMARY KEY,
    project_id  INTEGER REFERENCES projects (id) ON DELETE CASCADE,
    name        TEXT    NOT NULL COLLATE NOCASE,
    folder      TEXT    NOT NULL DEFAULT '',
    description TEXT,
    criticality INTEGER NOT NULL CHECK (criticality BETWEEN 1 AND 5),
    condition   TEXT,
    join_def    TEXT,
    copied_from TEXT,
    created_at  TEXT    NOT NULL,
    created_by  TEXT    NOT NULL,
    updated_at  TEXT    NOT NULL,
    updated_by  TEXT    NOT NULL
);
CREATE UNIQUE INDEX rules_name ON rules (COALESCE(project_id, 0), name);
