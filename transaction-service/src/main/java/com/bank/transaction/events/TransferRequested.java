package com.bank.transaction.events;

import java.time.Instant;
import java.util.UUID;

/**
 * A thin event: it only says WHICH transfer to execute. The worker is in the same service and
 * reads the current state from its own database, so the message can never be stale.
 */
public record TransferRequested(UUID eventId, String eventType, Instant occurredAt, UUID transactionId) {
    public static final String TYPE = "TransferRequested";
}
