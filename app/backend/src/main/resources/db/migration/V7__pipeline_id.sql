-- Which pipeline each row belongs to (T30), so several can share one database without mixing. There
-- is one so far, and everything already recorded is its: 'default', as V5 names its thresholds.
-- Added while the tables are small and nobody's decisions are in them.

ALTER TABLE audit_entry ADD COLUMN pipeline_id TEXT NOT NULL DEFAULT 'default';

-- V2's index with the pipeline in front, because trust is now counted in one pipeline at a time.
DROP INDEX idx_audit_entry_decision;
CREATE INDEX idx_audit_entry_decision ON audit_entry (pipeline_id, action_type, recorded_at, id);

-- Rebuilt, because SQLite cannot change a primary key in place. Two pipelines may each capture a
-- meeting with the same title. The other columns are as V4 describes them.
CREATE TABLE captured_item_by_pipeline (
    pipeline_id TEXT    NOT NULL,
    title       TEXT    NOT NULL,
    captured_at INTEGER NOT NULL,
    stored_at   INTEGER,
    PRIMARY KEY (pipeline_id, title)
);
INSERT INTO captured_item_by_pipeline (pipeline_id, title, captured_at, stored_at)
SELECT 'default', title, captured_at, stored_at FROM captured_item;
DROP TABLE captured_item;
ALTER TABLE captured_item_by_pipeline RENAME TO captured_item;
