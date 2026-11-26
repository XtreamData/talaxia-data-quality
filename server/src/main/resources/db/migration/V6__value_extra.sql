-- Talaxia Data Quality 0.6.0: a kept value can carry more than its count. A correlation keeps, per group, the values of
-- its columns and the group's statistics (minimum, average, maximum of a number; first and last date), as JSON.
ALTER TABLE run_values ADD COLUMN extra TEXT;
