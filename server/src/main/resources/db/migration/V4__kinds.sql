-- Talaxia Data Quality 0.4.0: kinds of analysis. A column analysis profiles the columns of a table; a redundancy
-- analysis looks for the key values of table A in table B (and back); a functional dependency analysis checks that a
-- column decides another. Match and correlation follow in 0.5.0 and 0.6.0. What a kind runs is in its definition (JSON).
ALTER TABLE analyses ADD COLUMN kind TEXT NOT NULL DEFAULT 'column'
    CHECK (kind IN ('column', 'redundancy', 'dependency', 'match', 'correlation'));
ALTER TABLE analysis_versions ADD COLUMN kind TEXT NOT NULL DEFAULT 'column';
