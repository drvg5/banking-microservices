package com.bank.transaction.client;

/** A business rejection from account-service (insufficient funds, frozen account, not found). */
public class AccountOperationException extends RuntimeException {
    private final int status;

    public AccountOperationException(String message, int status) {
        super(message);
        this.status = status;
    }

    public int getStatus() { return status; }
}
