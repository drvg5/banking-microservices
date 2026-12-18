package com.bank.notification.messaging;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * notification-service's OWN copy of the event contract, not a shared jar. It declares only the
 * fields it uses and ignores the rest ("tolerant reader"), so the producer can add fields without
 * breaking us. Enums are read as plain strings for the same reason.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record TransactionEvent(int schemaVersion, UUID eventId, String eventType, Instant occurredAt,
                               UUID transactionId, String type, String status,
                               UUID fromAccountId, UUID toAccountId, BigDecimal amount, String currency,
                               String failureReason) { }
