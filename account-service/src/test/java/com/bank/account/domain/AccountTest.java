package com.bank.account.domain;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccountTest {

    private Account newAccount() {
        return new Account("0000000001", UUID.randomUUID(), AccountType.CHECKING, "usd");
    }

    @Test
    void creditThenDebitUpdatesBalance() {
        Account a = newAccount();
        a.credit(new BigDecimal("100.00"));
        a.debit(new BigDecimal("40.00"));
        assertThat(a.getBalance()).isEqualByComparingTo("60.00");
        assertThat(a.getCurrency()).isEqualTo("USD");
    }

    @Test
    void debitBeyondBalanceIsRejected() {
        Account a = newAccount();
        a.credit(new BigDecimal("10"));
        assertThatThrownBy(() -> a.debit(new BigDecimal("10.01")))
                .isInstanceOf(InsufficientFundsException.class);
        assertThat(a.getBalance()).isEqualByComparingTo("10");
    }

    @Test
    void frozenAccountRejectsMovements() {
        Account a = newAccount();
        a.changeStatus(AccountStatus.FROZEN);
        assertThatThrownBy(() -> a.credit(BigDecimal.ONE)).isInstanceOf(AccountNotActiveException.class);
    }

    @Test
    void nonPositiveAmountsAreRejected() {
        Account a = newAccount();
        assertThatThrownBy(() -> a.credit(BigDecimal.ZERO)).isInstanceOf(IllegalArgumentException.class);
    }
}
