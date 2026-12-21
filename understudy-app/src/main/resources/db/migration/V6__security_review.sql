-- What the security review of December 2026 asked for. Portable SQL: runs unchanged on H2 and PostgreSQL.

-- Identifies the inputs, limits and when-missing values a challenger was trained with; NULL for challengers from before.
ALTER TABLE challenger ADD COLUMN policy_fingerprint VARCHAR(64);

-- The identity provider's permanent id behind changed_by and reviewed_by, so that a new name does not make a second
-- person of the same account; NULL without one.
ALTER TABLE challenger_status_change ADD COLUMN changed_by_id VARCHAR(255);
ALTER TABLE prediction ADD COLUMN reviewed_by_id VARCHAR(255);

-- The generated child process an operator confirmed, as one hash per element (JSON); NULL while only the one of the
-- stored proposal is approved.
ALTER TABLE challenger ADD COLUMN approved_child VARCHAR(1000000);

-- When the processes of a graduated challenger were last compared with the approved ones. The clock starts now for
-- challengers that are graduated already.
ALTER TABLE challenger ADD COLUMN process_checked_at TIMESTAMP WITH TIME ZONE;
UPDATE challenger SET process_checked_at = CURRENT_TIMESTAMP;
