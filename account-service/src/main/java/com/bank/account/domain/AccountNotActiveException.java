package com.bank.account.domain;

public class AccountNotActiveException extends RuntimeException {
    public AccountNotActiveException(String accountNumber, AccountStatus status) {
        super("Account " + accountNumber + " is " + status);
    }
}
