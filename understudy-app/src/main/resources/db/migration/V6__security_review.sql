-- What the security review of December 2026 asked for. Portable SQL: runs unchanged on H2 and PostgreSQL.

-- Identifies the inputs, limits and when-missing values a challenger was trained with; NULL for challengers from before.
ALTER TABLE challenger ADD COLUMN policy_fingerprint VARCHAR(64);
