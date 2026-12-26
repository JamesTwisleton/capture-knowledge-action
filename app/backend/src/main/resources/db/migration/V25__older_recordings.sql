-- A recording that was in the folder before CKA was told to watch it (T25). It is not captured, unless the person
-- who approved the change asked for the older ones too.
ALTER TABLE captured_item ADD COLUMN skipped INTEGER NOT NULL DEFAULT 0;
