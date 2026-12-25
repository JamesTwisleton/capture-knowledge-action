-- One row for each chain of a deleted meeting. Nothing here says what the meeting was about.
CREATE TABLE deleted_meeting (
    chain_id    TEXT    NOT NULL PRIMARY KEY,
    pipeline_id TEXT    NOT NULL,
    -- A SHA-256 of the pipeline and the title, so that the meeting is recognised if it comes back.
    fingerprint TEXT    NOT NULL,
    deleted_by  TEXT    NOT NULL,
    deleted_at  INTEGER NOT NULL
);
