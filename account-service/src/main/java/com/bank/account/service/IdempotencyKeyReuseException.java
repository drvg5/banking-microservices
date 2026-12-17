package com.bank.account.service;

public class IdempotencyKeyReuseException extends RuntimeException {
    public IdempotencyKeyReuseException(String key) {
        super("Operation id " + key + " was already used for a different request");
    }
}
