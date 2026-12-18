-- Stage 2: transfers are accepted first and executed asynchronously.

-- Optimistic locking: if Kafka redelivers a transfer to a second worker (e.g. during a rebalance),
-- only one of them can record the outcome, so the outcome event is written exactly once.
ALTER TABLE transactions ADD COLUMN version BIGINT NOT NULL DEFAULT 0;

-- Transactional outbox. A row is inserted in the SAME local transaction as the business change,
-- and a relay publishes it to Kafka afterwards. Either both happen or neither does.
CREATE TABLE outbox_events (
    id             UUID PRIMARY KEY,              -- also the eventId consumers de-duplicate on
    seq            BIGINT GENERATED ALWAYS AS IDENTITY UNIQUE,  -- publish order
    aggregate_type VARCHAR(50)  NOT NULL,
    aggregate_id   UUID         NOT NULL,
    event_type     VARCHAR(100) NOT NULL,
    topic          VARCHAR(200) NOT NULL,
    message_key    VARCHAR(100) NOT NULL,         -- Kafka key: decides the partition, so the ordering
    payload        TEXT         NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL,
    published_at   TIMESTAMPTZ,
    attempts       INT          NOT NULL DEFAULT 0,
    last_error     VARCHAR(500)
);

-- The relay only ever looks for unpublished rows, so index just those.
CREATE INDEX idx_outbox_unpublished ON outbox_events (seq) WHERE published_at IS NULL;
