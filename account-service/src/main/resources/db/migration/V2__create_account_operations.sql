-- Idempotency ledger for internal debit/credit calls.
-- Callers retry on timeouts; the operation_id makes a retried debit a no-op instead of a double debit.
CREATE TABLE account_operations (
    operation_id  VARCHAR(100)   PRIMARY KEY,
    account_id    UUID           NOT NULL REFERENCES accounts (id),
    type          VARCHAR(10)    NOT NULL,
    amount        NUMERIC(19, 4) NOT NULL,
    created_at    TIMESTAMPTZ    NOT NULL
);
