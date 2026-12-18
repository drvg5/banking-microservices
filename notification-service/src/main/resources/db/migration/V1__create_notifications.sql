CREATE TABLE notifications (
    id             UUID PRIMARY KEY,
    account_id     UUID         NOT NULL,
    transaction_id UUID         NOT NULL,
    event_id       UUID         NOT NULL,
    message        VARCHAR(500) NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL
);
CREATE INDEX idx_notifications_account ON notifications (account_id, created_at DESC);

-- Idempotent consumer: remember every event we have handled. The insert into this table and the
-- business change commit in ONE local transaction, so "handled" and "recorded as handled" can't diverge.
CREATE TABLE processed_events (
    event_id     UUID PRIMARY KEY,
    event_type   VARCHAR(100) NOT NULL,
    processed_at TIMESTAMPTZ  NOT NULL
);
