-- A step CKA could not finish for one event, until a person retries or dismisses it (T17). RabbitMQ's
-- cka.failed queue is emptied into this table, which has the reason and does not forget after 14 days.
CREATE TABLE failed_event (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    -- Null when the event cannot be read, for example one written by an older version.
    pipeline_id     TEXT,
    chain_id        TEXT,
    -- The meeting's, when the event carries it: a failed summary may have no row in meeting.
    title           TEXT,
    -- Whose step it was, and which message. Together they make a repeated message harmless.
    subscriber      TEXT    NOT NULL,
    message_id      TEXT    NOT NULL,
    -- The event, as it was on the wire, so the whole meeting. Null once it is done or dismissed.
    type            TEXT,
    body            BLOB,
    -- What the step had already made and could not hand on, so that it is not made twice.
    unsent_type     TEXT,
    unsent_body     BLOB,
    error           TEXT    NOT NULL,
    -- Whether the decision provider is what failed, so that another one may do better.
    decision_failed INTEGER NOT NULL,
    failed_at       INTEGER NOT NULL,
    -- FAILED, RETRYING, DONE or DISMISSED.
    state           TEXT    NOT NULL,
    UNIQUE (subscriber, message_id)
);

-- Whether the subscriber finished the event. A summary or a note that is announced again, because nobody
-- could tell whether the first time arrived, must not be handled again by a step that has.
ALTER TABLE started_event ADD COLUMN finished INTEGER NOT NULL DEFAULT 0;
