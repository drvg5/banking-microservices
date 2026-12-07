CREATE TABLE accounts (
    id              UUID PRIMARY KEY,
    account_number  VARCHAR(20)    NOT NULL UNIQUE,
    customer_id     UUID           NOT NULL,
    type            VARCHAR(20)    NOT NULL,
    currency        VARCHAR(3)     NOT NULL,
    balance         NUMERIC(19, 4) NOT NULL CHECK (balance >= 0),
    status          VARCHAR(20)    NOT NULL,
    version         BIGINT         NOT NULL,
    created_at      TIMESTAMPTZ    NOT NULL
);

CREATE INDEX idx_accounts_customer_id ON accounts (customer_id);
