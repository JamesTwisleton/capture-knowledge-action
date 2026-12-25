-- Every version of a pipeline's settings (T25): which providers it used, and with what. The newest is in use.
CREATE TABLE pipeline_configuration (
    pipeline_id TEXT    NOT NULL,
    -- Counted within the pipeline, from 1.
    version     INTEGER NOT NULL,
    made_at     INTEGER NOT NULL,
    -- 'settings' when CKA found them changed as it started, and otherwise a person's user ID.
    made_by     TEXT    NOT NULL,
    -- JSON, from each setting's name to its value. For a secret it is the secret's name, never the secret.
    settings    TEXT    NOT NULL,
    PRIMARY KEY (pipeline_id, version)
);

-- Going back is a new version with the old settings, so that what was in use on a given day stays known.
CREATE TRIGGER pipeline_configuration_never_edited BEFORE UPDATE ON pipeline_configuration
BEGIN SELECT RAISE(ABORT, 'a configuration version is never edited: add another'); END;
CREATE TRIGGER pipeline_configuration_kept BEFORE DELETE ON pipeline_configuration
BEGIN SELECT RAISE(ABORT, 'a configuration version is never deleted'); END;
