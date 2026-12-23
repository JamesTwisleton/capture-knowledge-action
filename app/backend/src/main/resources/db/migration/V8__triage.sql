-- What the screens show and people decide on (T15). The audit chain stays the history; these hold the
-- present state, and what the chain keeps only as words: the ticket and the passage.

-- When it was captured is in the chain_id, which is a UUIDv7.
CREATE TABLE meeting (
    chain_id     TEXT NOT NULL PRIMARY KEY,
    pipeline_id  TEXT NOT NULL,
    title        TEXT NOT NULL,
    content_type TEXT NOT NULL,
    source_uri   TEXT NOT NULL,
    -- Where its note is: the knowledge provider's own identifier, to read it again, and what a comment
    -- tells people. Both null until the note is written.
    page_id       TEXT,
    page_location TEXT
);

-- Everything proposed, applied or failed. There is no foreign key to meeting, because the same event
-- can arrive twice and out of order. The states are not listed in a CHECK, because SQLite would have
-- to rebuild the table to add one.
CREATE TABLE action (
    id              INTEGER PRIMARY KEY AUTOINCREMENT,
    pipeline_id     TEXT    NOT NULL,
    chain_id        TEXT    NOT NULL,
    work_item_id    TEXT    NOT NULL,
    type            TEXT    NOT NULL,
    excerpt         TEXT    NOT NULL,
    confidence      REAL    NOT NULL,
    -- A comment that waits although its confidence reached this was held back: its meeting had used up
    -- its automatic comments.
    threshold       REAL    NOT NULL,
    provider        TEXT    NOT NULL,
    model           TEXT    NOT NULL,
    created_at      INTEGER NOT NULL,
    state           TEXT    NOT NULL,
    error           TEXT,
    -- All three null until a person decides, so also when CKA acted by itself.
    decided_by      TEXT,
    decided_at      INTEGER,
    -- 1 when one click decided several, which T23 does not count as evidence.
    decided_in_bulk INTEGER,
    -- What makes a repeated event harmless.
    UNIQUE (chain_id, work_item_id, type)
);

-- Talk that may be about a ticket CKA was not shown. T23 lets a person link or dismiss one.
CREATE TABLE unmatched_mention (
    id           INTEGER PRIMARY KEY AUTOINCREMENT,
    pipeline_id  TEXT    NOT NULL,
    chain_id     TEXT    NOT NULL,
    excerpt      TEXT    NOT NULL,
    confidence   REAL    NOT NULL,
    provider     TEXT    NOT NULL,
    model        TEXT    NOT NULL,
    found_at     INTEGER NOT NULL,
    state        TEXT    NOT NULL DEFAULT 'OPEN',
    work_item_id TEXT,
    decided_by   TEXT,
    decided_at   INTEGER,
    UNIQUE (chain_id, excerpt)
);
