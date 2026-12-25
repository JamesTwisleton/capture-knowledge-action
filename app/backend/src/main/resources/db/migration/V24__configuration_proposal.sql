-- Settings somebody proposed (T25). They change nothing until a person approves them and the new
-- connections answer. pipeline_configuration then gets the version after this one's based_on.
CREATE TABLE configuration_proposal (
    id          INTEGER PRIMARY KEY AUTOINCREMENT,
    pipeline_id TEXT    NOT NULL,
    -- The version in use when it was proposed. It can only be approved while that one still is.
    based_on    INTEGER NOT NULL,
    -- JSON, from each setting's name to its new value. Never a secret, nor the name of one.
    changes     TEXT    NOT NULL,
    proposed_by TEXT    NOT NULL,
    proposed_at INTEGER NOT NULL,
    -- PROPOSED, CHECKING, SWITCHED, FAILED or DISCARDED
    state       TEXT    NOT NULL,
    -- Who approved or discarded it, and when.
    decided_by  TEXT,
    decided_at  INTEGER,
    -- Why it FAILED.
    reason      TEXT
);

-- What a person approves is what they were shown.
CREATE TRIGGER configuration_proposal_never_edited
BEFORE UPDATE OF pipeline_id, based_on, changes, proposed_by, proposed_at ON configuration_proposal
BEGIN SELECT RAISE(ABORT, 'a proposal is never edited: make another'); END;
