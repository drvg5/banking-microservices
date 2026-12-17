package com.bank.transaction.service;

import com.bank.transaction.client.AccountClient;
import com.bank.transaction.client.AccountClient.AccountView;
import com.bank.transaction.client.AccountOperationException;
import com.bank.transaction.domain.Transaction;
import com.bank.transaction.domain.TransactionRepository;
import com.bank.transaction.domain.TransactionStatus;
import com.bank.transaction.domain.TransactionType;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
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

    private static CallNotPermittedException breakerOpen() {
        return CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("accountService"));
    }

    @Test
    void happyPathCompletesWithDistinctOperationIdsPerLeg() {
        Transaction tx = service.transfer("k1", from, to, amount);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.COMPLETED);
        verify(accounts).debit(from, amount, tx.getId() + ":debit");
        verify(accounts).credit(to, amount, tx.getId() + ":credit");
    }

    @Test
    void rejectedDebitFailsWithoutMovingMoney() {
        when(accounts.debit(eq(from), eq(amount), anyString())).thenThrow(new AccountOperationException("Insufficient funds", 422));
        Transaction tx = service.transfer("k2", from, to, amount);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.FAILED);
        verify(accounts, never()).credit(any(), any(), anyString());
    }

    @Test
    void openBreakerOnDebitFailsFastBecauseNothingWasSent() {
        when(accounts.debit(eq(from), eq(amount), anyString())).thenThrow(breakerOpen());
        Transaction tx = service.transfer("k3", from, to, amount);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.FAILED);
        assertThat(tx.getFailureReason()).contains("circuit open");
    }

    @Test
    void timedOutDebitIsLeftInDoubtNotFailed() {
        when(accounts.debit(eq(from), eq(amount), anyString())).thenThrow(new ResourceAccessException("Read timed out"));
        Transaction tx = service.transfer("k4", from, to, amount);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.PENDING);
        assertThat(tx.getFailureReason()).contains("Debit outcome unknown");
        verify(accounts, never()).credit(any(), any(), anyString());
    }

    @Test
    void businessRejectionOfCreditIsCompensated() {
        when(accounts.credit(eq(to), eq(amount), anyString())).thenThrow(new AccountOperationException("Account frozen", 422));
        Transaction tx = service.transfer("k5", from, to, amount);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.COMPENSATED);
        verify(accounts).credit(from, amount, tx.getId() + ":reverse-debit");
    }

    @Test
    void timedOutCreditIsNeverCompensatedBlindly() {
        // If the credit actually landed and we reversed the debit, we would have created money.
        when(accounts.credit(eq(to), eq(amount), anyString())).thenThrow(new ResourceAccessException("Read timed out"));
        Transaction tx = service.transfer("k6", from, to, amount);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.PENDING);
        verify(accounts, never()).credit(eq(from), any(), anyString());
    }

    @Test
    void failedCompensationNeedsReview() {
        when(accounts.credit(eq(to), eq(amount), anyString())).thenThrow(new AccountOperationException("Account frozen", 422));
        when(accounts.credit(eq(from), eq(amount), anyString())).thenThrow(breakerOpen());
        Transaction tx = service.transfer("k7", from, to, amount);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.NEEDS_REVIEW);
    }

    @Test
    void replayedIdempotencyKeyReturnsOriginalWithoutCallingAccounts() {
        Transaction original = new Transaction("k8", TransactionType.TRANSFER, from, to, amount, "USD");
        when(repository.findByIdempotencyKey("k8")).thenReturn(Optional.of(original));
        assertThat(service.transfer("k8", from, to, amount)).isSameAs(original);
        verifyNoInteractions(accounts);
    }
}
