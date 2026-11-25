-- Talaxia Data Quality 0.5.0: the groups a match run found. Data Quality keeps each group's key values (to fetch its
-- rows again, live) and its matched pairs, never the rows' other values.
CREATE TABLE run_groups (
    run_id    INTEGER NOT NULL REFERENCES runs (id) ON DELETE CASCADE,
    group_no  INTEGER NOT NULL,
    size      INTEGER NOT NULL,
    review    INTEGER NOT NULL,
    min_score REAL    NOT NULL,
    -- JSON: one array of key values per row, [["1204"], ["1877"]]
    keys      TEXT    NOT NULL,
    -- JSON: matched pairs, [[a, b, score, rule, confident]] (a, b: positions in keys)
    pairs     TEXT    NOT NULL,
    PRIMARY KEY (run_id, group_no)
);
CREATE INDEX run_groups_review ON run_groups (run_id, review, group_no);
