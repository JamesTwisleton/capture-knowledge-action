-- The mention floor its confidence was compared with (T23), kept because a person will be able to move the
-- floor. A comment made by linking carries it. Every older row was compared with 0.5, the only floor so far.
ALTER TABLE unmatched_mention ADD COLUMN threshold REAL NOT NULL DEFAULT 0.5;
