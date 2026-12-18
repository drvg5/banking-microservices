package com.bank.transaction.service;

/**
 * The transfer could not finish now, for a reason that may go away (account-service down, slow,
 * or its breaker open). Thrown out of the Kafka listener so the message is redelivered with backoff.
 * Retrying is safe because every step is idempotent.
 */
public class RetryableTransferException extends RuntimeException {
    public RetryableTransferException(String message, Throwable cause) {
        super(message, cause);
    }
}
