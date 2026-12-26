-- Settings can change while CKA runs (T25-3).

-- What the settings file said when this version was made. A start compares the file with this and not
-- with the version, which a person may have changed since. Null for a version from before this column,
-- which was made from the file alone.
ALTER TABLE pipeline_configuration ADD COLUMN settings_file TEXT;

-- The tracker this action's ticket is in, in the provider's own words. Null for an action from before
-- this column, or one that was already on its way when CKA was upgraded.
ALTER TABLE action ADD COLUMN tracker TEXT;
