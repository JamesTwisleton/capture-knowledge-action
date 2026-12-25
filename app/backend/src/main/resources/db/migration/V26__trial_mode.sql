-- Trial mode (T28): CKA judges and records, and changes no ticket.

-- One row, which the audit trail has the history of. If it is lost, CKA cannot tell, and changes no ticket.
-- Apart from pipeline_configuration, so that neither the settings file nor a restart can switch it.
CREATE TABLE trial_mode (
    id         INTEGER PRIMARY KEY,
    is_on      INTEGER NOT NULL,
    -- Null until somebody switches it.
    changed_at INTEGER,
    changed_by TEXT
);
INSERT INTO trial_mode (id, is_on) VALUES (1, 0);

-- TRIED when CKA began to judge it with the mode on, and JUDGED when it finished. Nothing is ever posted about
-- such a meeting. Null for every other.
ALTER TABLE meeting ADD COLUMN trial TEXT;

-- 1 for a comment CKA would have posted without asking.
ALTER TABLE action ADD COLUMN held_back INTEGER NOT NULL DEFAULT 0;

-- What somebody who was there says was discussed, before they see what CKA found. Written once.
CREATE TABLE trial_answer (
    chain_id  TEXT    NOT NULL PRIMARY KEY,
    -- A JSON array of ticket IDs.
    tickets   TEXT    NOT NULL,
    listed_by TEXT    NOT NULL,
    listed_at INTEGER NOT NULL
);
