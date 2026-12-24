-- When a person last moved each mention line (T23), because a decision made before that is no evidence for
-- moving it again. Null until somebody does. The close line has none: every close waits, so nothing moves it.
ALTER TABLE action_threshold ADD COLUMN mention_moved_at INTEGER;
ALTER TABLE action_threshold ADD COLUMN mention_floor_moved_at INTEGER;
