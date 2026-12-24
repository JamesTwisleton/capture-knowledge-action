-- What the decision provider's scores are compared with (T08, PRD 9.1). In the database and not in
-- configuration because T23 lets a person change them while CKA runs.
CREATE TABLE action_threshold (
    -- One row per pipeline, so one read sees values that belong together. T30 adds more pipelines.
    pipeline_id   TEXT NOT NULL PRIMARY KEY,
    -- At or above: comment automatically. Below: propose the comment.
    mention       REAL NOT NULL CHECK (mention BETWEEN 0 AND 1),
    -- Below this it is not a mention at all. Without it, one yes/no question per ticket would
    -- propose a comment on every ticket in the repository.
    mention_floor REAL NOT NULL CHECK (mention_floor BETWEEN 0 AND mention),
    -- Check 3, for closing an item. Each later action type adds its own column.
    close         REAL NOT NULL CHECK (close BETWEEN 0 AND 1)
);

INSERT INTO action_threshold (pipeline_id, mention, mention_floor, close) VALUES ('default', 0.9, 0.5, 0.9);

-- The threshold each score was compared with. Null for steps nobody scored, and for rows written
-- before this column.
ALTER TABLE audit_entry ADD COLUMN threshold REAL;
