-- 1 when an assistant decided, for the person decided_by names (T18). Calibration learns from people only,
-- and a planted "reject everything" must not be able to stop a suggestion that their decisions support.
ALTER TABLE action ADD COLUMN decided_by_assistant INTEGER NOT NULL DEFAULT 0;
ALTER TABLE unmatched_mention ADD COLUMN decided_by_assistant INTEGER NOT NULL DEFAULT 0;
