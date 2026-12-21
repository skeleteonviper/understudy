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

-- A graduation proposal is never replaced: when a demoted challenger is graduated from another process model, its new
-- proposal is a further revision. The table is copied, because H2 and PostgreSQL drop a primary key differently.
CREATE TABLE graduation_file_revision (
    task_ref           VARCHAR(512)             NOT NULL,
    challenger_version INT                      NOT NULL,
    file_name          VARCHAR(255)             NOT NULL,
    content            TEXT                     NOT NULL,
    created_at         TIMESTAMP WITH TIME ZONE NOT NULL,
    revision           INT                      DEFAULT 1 NOT NULL,
    PRIMARY KEY (task_ref, challenger_version, revision, file_name),
    CONSTRAINT fk_graduation_file_revision_challenger
        FOREIGN KEY (task_ref, challenger_version) REFERENCES challenger (task_ref, version)
);
INSERT INTO graduation_file_revision (task_ref, challenger_version, file_name, content, created_at)
    SELECT task_ref, challenger_version, file_name, content, created_at FROM graduation_file;
DROP TABLE graduation_file;
ALTER TABLE graduation_file_revision RENAME TO graduation_file;
