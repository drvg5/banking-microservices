CREATE TABLE transactions (
    id               UUID PRIMARY KEY,
    idempotency_key  VARCHAR(100)   NOT NULL UNIQUE,
    type             VARCHAR(20)    NOT NULL,
    from_account_id  UUID,
    to_account_id    UUID,
    amount           NUMERIC(19, 4) NOT NULL CHECK (amount > 0),
    currency         VARCHAR(3)     NOT NULL,
    status           VARCHAR(20)    NOT NULL,
    failure_reason   VARCHAR(500),
    created_at       TIMESTAMPTZ    NOT NULL,
    updated_at       TIMESTAMPTZ    NOT NULL
);

CREATE INDEX idx_tx_from ON transactions (from_account_id);
CREATE INDEX idx_tx_to   ON transactions (to_account_id);
