package com.bank.transaction.events;

import com.bank.transaction.domain.Transaction;
import com.bank.transaction.domain.TransactionStatus;
import com.bank.transaction.domain.TransactionType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * A fat event for OTHER services: it carries the full state they need, because they can't
 * (and must not) read our database. Additive changes only; bump schemaVersion for breaking ones.
 *
 * eventId is the consumers' de-duplication key. It is the outbox row id, so it stays the same
 * however many times the relay re-publishes the row.
 */
public record TransactionEvent(int schemaVersion, UUID eventId, String eventType, Instant occurredAt,
                               UUID transactionId, TransactionType type, TransactionStatus status,
                               UUID fromAccountId, UUID toAccountId, BigDecimal amount, String currency,
                               String failureReason) {

    public static TransactionEvent of(UUID eventId, Transaction t) {
        return new TransactionEvent(1, eventId, eventTypeFor(t.getStatus()), Instant.now(), t.getId(), t.getType(),
                t.getStatus(), t.getFromAccountId(), t.getToAccountId(), t.getAmount(), t.getCurrency(),
                t.getFailureReason());
    }

    /** Past tense, business language: something that HAS happened. */
    static String eventTypeFor(TransactionStatus status) {
        return switch (status) {
            case COMPLETED -> "TransactionCompleted";
            case FAILED -> "TransactionFailed";
            case COMPENSATED -> "TransactionReversed";
            case NEEDS_REVIEW -> "TransactionNeedsReview";
            case PENDING -> throw new IllegalArgumentException("PENDING is not an outcome");
        };
    }
}
