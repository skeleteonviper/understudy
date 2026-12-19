-- Free text waiting for the language model to answer the policy's questions about it. A row lives only until it is
-- read: the text itself is never kept.
CREATE TABLE pending_text (
    user_task_key BIGINT                   PRIMARY KEY,
    task_ref      VARCHAR(512)             NOT NULL,
    texts         VARCHAR(1000000)         NOT NULL, -- source variables as JSON
    attempts      INT                      NOT NULL,
    claimed_until TIMESTAMP WITH TIME ZONE NOT NULL  -- one replica works on it until then; also the retry delay
);

-- The model and questions that produced a challenger's text inputs; NULL when it reads no text.
ALTER TABLE challenger ADD COLUMN reader VARCHAR(512);
