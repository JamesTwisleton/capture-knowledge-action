-- What a meeting is known by, and where its note is, no longer depend on its title (T24). Two meetings may
-- share a title, and another notes product holds none of the notes written so far.

-- Rebuilt, because SQLite cannot change a primary key in place.
CREATE TABLE captured_item_by_source (
    pipeline_id TEXT    NOT NULL,
    -- The capture provider's name and its own ID for the meeting. Only the title for a meeting captured
    -- before this, because nothing else was kept.
    source_id   TEXT    NOT NULL,
    title       TEXT    NOT NULL,
    captured_at INTEGER NOT NULL,
    -- When its note was written, or null until it has been.
    stored_at   INTEGER,
    -- Which product and folder the note is in, and its ID there. Null for a note written before this. CKA
    -- cannot tell whether such a note was deleted, so it never captures that meeting again by itself.
    page_store  TEXT,
    page_id     TEXT,
    PRIMARY KEY (pipeline_id, source_id)
);

-- Until now stored_at was filled in up to a minute after the note was written, by a check that has gone. So a
-- meeting whose latest attempt has a note is marked here, or it would be offered for another paid summary.
INSERT INTO captured_item_by_source (pipeline_id, source_id, title, captured_at, stored_at)
SELECT pipeline_id, title, title, captured_at,
    COALESCE(stored_at, CASE WHEN (
        SELECT m.page_id FROM meeting m WHERE m.pipeline_id = c.pipeline_id AND m.title = c.title
        ORDER BY m.chain_id DESC LIMIT 1) IS NOT NULL THEN captured_at END)
FROM captured_item c;
DROP TABLE captured_item;
ALTER TABLE captured_item_by_source RENAME TO captured_item;

ALTER TABLE meeting ADD COLUMN source_id TEXT;
ALTER TABLE meeting ADD COLUMN page_store TEXT;
UPDATE meeting SET source_id = title;
-- To leave out a page a later meeting was written over, every page is looked up by its ID.
CREATE INDEX idx_meeting_page ON meeting (page_id);

ALTER TABLE failed_event ADD COLUMN source_id TEXT;
UPDATE failed_event SET source_id = title;
