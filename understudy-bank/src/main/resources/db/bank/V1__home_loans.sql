-- The bank's own records. Camunda holds where an application is; these tables hold what the bank must keep.
CREATE TABLE application (
    id              VARCHAR(64)   PRIMARY KEY,
    amount          NUMERIC(14,2) NOT NULL,
    income          NUMERIC(14,2),
    income_waived   BOOLEAN       NOT NULL,
    debt_ratio      INTEGER,
    loan_to_value   NUMERIC(8,3),
    purpose         VARCHAR(32)   NOT NULL,
    occupancy       VARCHAR(32)   NOT NULL,
    first_lien      BOOLEAN       NOT NULL,
    credit_line     BOOLEAN       NOT NULL,
    status          VARCHAR(32)   NOT NULL,
    decision        VARCHAR(16),
    decided_by      VARCHAR(64),
    denial_reasons  VARCHAR(400),
    received_at     TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
    updated_at      TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL
);

-- The account the loan is paid out to.
CREATE TABLE account (
    application_id  VARCHAR(64)   PRIMARY KEY REFERENCES application (id),
    closed          BOOLEAN       DEFAULT FALSE NOT NULL
);

-- Letters to customers, for whatever system prints or mails them.
CREATE TABLE outbox (
    application_id  VARCHAR(64)   NOT NULL REFERENCES application (id),
    letter          VARCHAR(32)   NOT NULL,
    body            VARCHAR(1000) NOT NULL,
    created_at      TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
    PRIMARY KEY (application_id, letter)
);

-- Double entry: every movement takes from one account and gives to another. The key makes a repeated job harmless.
CREATE TABLE ledger (
    application_id  VARCHAR(64)   NOT NULL REFERENCES application (id),
    entry           VARCHAR(16)   NOT NULL,
    debit           VARCHAR(32)   NOT NULL,
    credit          VARCHAR(32)   NOT NULL,
    amount          NUMERIC(14,2) NOT NULL,
    created_at      TIMESTAMP WITH TIME ZONE DEFAULT CURRENT_TIMESTAMP NOT NULL,
    PRIMARY KEY (application_id, entry)
);
