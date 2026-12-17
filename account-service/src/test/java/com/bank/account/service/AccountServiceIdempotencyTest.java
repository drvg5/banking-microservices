package com.bank.account.service;

import com.bank.account.client.CustomerClient;
import com.bank.account.domain.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class AccountServiceIdempotencyTest {

    /** Runs callbacks inline: we are testing the idempotency logic, not Spring's transactions. */
    static class InlineTransactionTemplate extends TransactionTemplate {
        @Override
        public <T> T execute(TransactionCallback<T> action) {
            return action.doInTransaction(null);
        }
    }

    private final AccountRepository accounts = mock(AccountRepository.class);
    private final AccountOperationRepository operations = mock(AccountOperationRepository.class);
    private final AccountService service = new AccountService(accounts, operations,
            mock(CustomerClient.class), new InlineTransactionTemplate());

    private Account account;

    @BeforeEach
    void setUp() {
        account = new Account("0000000001", UUID.randomUUID(), AccountType.CHECKING, "USD");
        account.credit(new BigDecimal("100"));
        when(accounts.findById(account.getId())).thenReturn(Optional.of(account));
        when(accounts.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void firstDebitAppliesAndRecordsTheOperation() {
        when(operations.existsById("op-1")).thenReturn(false);
        service.debit(account.getId(), new BigDecimal("30"), "op-1");
        assertThat(account.getBalance()).isEqualByComparingTo("70");
        verify(operations).saveAndFlush(any(AccountOperation.class));
    }

    @Test
    void retriedDebitWithSameKeyIsANoOp() {
        when(operations.existsById("op-1")).thenReturn(true);
        when(operations.findById("op-1")).thenReturn(Optional.of(
                new AccountOperation("op-1", account.getId(), OperationType.DEBIT, new BigDecimal("30"))));

        service.debit(account.getId(), new BigDecimal("30"), "op-1");

        assertThat(account.getBalance()).isEqualByComparingTo("100"); // not debited again
        verify(operations, never()).saveAndFlush(any());
    }

    @Test
    void sameKeyWithDifferentAmountIsRejected() {
        when(operations.existsById("op-1")).thenReturn(true);
        when(operations.findById("op-1")).thenReturn(Optional.of(
                new AccountOperation("op-1", account.getId(), OperationType.DEBIT, new BigDecimal("30"))));

        assertThatThrownBy(() -> service.debit(account.getId(), new BigDecimal("999"), "op-1"))
                .isInstanceOf(IdempotencyKeyReuseException.class);
    }

    @Test
    void concurrentDuplicateThatLosesTheInsertRaceGetsTheWinnersResult() {
        when(operations.existsById("op-1")).thenReturn(false);
        when(operations.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate key"));
        when(operations.findById("op-1")).thenReturn(Optional.of(
                new AccountOperation("op-1", account.getId(), OperationType.DEBIT, new BigDecimal("30"))));

        Account result = service.debit(account.getId(), new BigDecimal("30"), "op-1");

        assertThat(result.getId()).isEqualTo(account.getId()); // answered, not a 500
    }
}
