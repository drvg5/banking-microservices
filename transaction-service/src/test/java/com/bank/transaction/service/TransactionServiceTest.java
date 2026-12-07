package com.bank.transaction.service;

import com.bank.transaction.client.AccountClient;
import com.bank.transaction.client.AccountClient.AccountView;
import com.bank.transaction.client.AccountOperationException;
import com.bank.transaction.domain.Transaction;
import com.bank.transaction.domain.TransactionRepository;
import com.bank.transaction.domain.TransactionStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class TransactionServiceTest {

    private final TransactionRepository repository = mock(TransactionRepository.class);
    private final AccountClient accounts = mock(AccountClient.class);
    private final TransactionService service = new TransactionService(repository, accounts);

    private final UUID from = UUID.randomUUID();
    private final UUID to = UUID.randomUUID();
    private final BigDecimal amount = new BigDecimal("25.00");

    @BeforeEach
    void setUp() {
        when(repository.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(repository.save(any(Transaction.class))).thenAnswer(inv -> inv.getArgument(0));
        when(accounts.get(from)).thenReturn(view(from));
        when(accounts.get(to)).thenReturn(view(to));
    }

    private AccountView view(UUID id) {
        return new AccountView(id, "0000000001", UUID.randomUUID(), "USD", BigDecimal.TEN, "ACTIVE");
    }

    @Test
    void happyPathCompletes() {
        Transaction tx = service.transfer("k1", from, to, amount);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.COMPLETED);
        verify(accounts).debit(from, amount);
        verify(accounts).credit(to, amount);
    }

    @Test
    void rejectedDebitFailsWithoutMovingMoney() {
        when(accounts.debit(from, amount)).thenThrow(new AccountOperationException("Insufficient funds", 422));
        Transaction tx = service.transfer("k2", from, to, amount);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.FAILED);
        verify(accounts, never()).credit(any(), any());
    }

    @Test
    void failedCreditIsCompensated() {
        when(accounts.credit(to, amount)).thenThrow(new AccountOperationException("Account frozen", 422));
        Transaction tx = service.transfer("k3", from, to, amount);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.COMPENSATED);
        verify(accounts).credit(from, amount);
    }

    @Test
    void failedCompensationNeedsReview() {
        when(accounts.credit(any(), any())).thenThrow(new RuntimeException("down"));
        Transaction tx = service.transfer("k4", from, to, amount);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.NEEDS_REVIEW);
    }

    @Test
    void replayedIdempotencyKeyReturnsOriginalWithoutCallingAccounts() {
        Transaction original = new Transaction("k5", com.bank.transaction.domain.TransactionType.TRANSFER,
                from, to, amount, "USD");
        when(repository.findByIdempotencyKey("k5")).thenReturn(Optional.of(original));
        assertThat(service.transfer("k5", from, to, amount)).isSameAs(original);
        verifyNoInteractions(accounts);
    }
}
