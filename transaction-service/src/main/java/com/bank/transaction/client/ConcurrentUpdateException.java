package com.bank.transaction.client;

/** account-service answered 409 (optimistic-lock conflict). Transient, so it is safe to retry. */
public class ConcurrentUpdateException extends RuntimeException {
    public ConcurrentUpdateException(String message) { super(message); }
}
