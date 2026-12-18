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
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.web.client.ResourceAccessException;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TransactionServiceTest {

    private final TransactionStore store = mock(TransactionStore.class);
    private final TransactionRepository repository = mock(TransactionRepository.class);
    private final AccountClient accounts = mock(AccountClient.class);
    private final TransactionService service = new TransactionService(store, repository, accounts);

    private final UUID from = UUID.randomUUID();
    private final UUID to = UUID.randomUUID();
    private final BigDecimal amount = new BigDecimal("25.00");
    private Transaction tx;

    @BeforeEach
    void setUp() {
        when(store.findByIdempotencyKey(any())).thenReturn(Optional.empty());
        when(store.accept(any())).thenAnswer(inv -> inv.getArgument(0));
        when(store.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(store.finish(any())).thenAnswer(inv -> inv.getArgument(0));
        when(accounts.get(from)).thenReturn(view(from, "USD"));
        when(accounts.get(to)).thenReturn(view(to, "USD"));
        tx = new Transaction("k", TransactionType.TRANSFER, from, to, amount, "USD");
        when(store.find(tx.getId())).thenReturn(Optional.of(tx));
    }

    private AccountView view(UUID id, String currency) {
        return new AccountView(id, "0000000001", UUID.randomUUID(), currency, BigDecimal.TEN, "ACTIVE");
    }

    private static CallNotPermittedException breakerOpen() {
        return CallNotPermittedException.createCallNotPermittedException(CircuitBreaker.ofDefaults("accountService"));
    }

    // ------------------------------------------------------------ accepting

    @Test
    void requestTransferQueuesWithoutCallingAccountService() {
        Transaction accepted = service.requestTransfer("k1", from, to, amount, "usd");
        assertThat(accepted.getStatus()).isEqualTo(TransactionStatus.PENDING);
        assertThat(accepted.getCurrency()).isEqualTo("USD");
        verify(store).accept(accepted); // row + outbox event, one local transaction
        verifyNoInteractions(accounts); // accepted even if account-service is down
    }

    @Test
    void replayedIdempotencyKeyReturnsOriginalWithoutQueueingAgain() {
        Transaction original = new Transaction("k8", TransactionType.TRANSFER, from, to, amount, "USD");
        when(store.findByIdempotencyKey("k8")).thenReturn(Optional.of(original));
        assertThat(service.requestTransfer("k8", from, to, amount, "USD")).isSameAs(original);
        verify(store, never()).accept(any());
    }

    // ------------------------------------------------------------ processing (the Kafka worker)

    @Test
    void happyPathCompletesAndPublishesOutcome() {
        service.processTransfer(tx.getId());
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.COMPLETED);
        verify(accounts).debit(from, amount, tx.getId() + ":debit");
        verify(accounts).credit(to, amount, tx.getId() + ":credit");
        verify(store).finish(tx);
    }

    @Test
    void duplicateDeliveryOfAFinishedTransferDoesNothing() {
        service.processTransfer(tx.getId());
        reset(accounts);
        service.processTransfer(tx.getId()); // redelivered message
        verifyNoInteractions(accounts);
        verify(store, times(1)).finish(tx);
    }

    @Test
    void rejectedDebitFailsWithoutMovingMoney() {
        when(accounts.debit(eq(from), eq(amount), anyString())).thenThrow(new AccountOperationException("Insufficient funds", 422));
        service.processTransfer(tx.getId());
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.FAILED);
        verify(accounts, never()).credit(any(), any(), anyString());
    }

    @Test
    void unknownAccountFailsTheTransfer() {
        when(accounts.get(to)).thenThrow(new AccountOperationException("Account " + to + " not available", 404));
        service.processTransfer(tx.getId());
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.FAILED);
        verify(accounts, never()).debit(any(), any(), anyString());
    }

    @Test
    void currencyMustMatchBothAccounts() {
        when(accounts.get(to)).thenReturn(view(to, "EUR"));
        service.processTransfer(tx.getId());
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.FAILED);
        assertThat(tx.getFailureReason()).contains("Currency mismatch");
    }

    @Test
    void openBreakerMeansRetryLaterNotFail() {
        // Sync (Stage 1): fail fast. Async: the client already has its 202, so just wait and retry.
        when(accounts.debit(eq(from), eq(amount), anyString())).thenThrow(breakerOpen());
        assertThatThrownBy(() -> service.processTransfer(tx.getId())).isInstanceOf(RetryableTransferException.class);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.PENDING);
        assertThat(tx.getFailureReason()).contains("will retry");
        verify(store, never()).finish(any());
    }

    @Test
    void timedOutCreditIsRetriedNeverCompensated() {
        // If the credit actually landed and we reversed the debit, we would have created money.
        when(accounts.credit(eq(to), eq(amount), anyString())).thenThrow(new ResourceAccessException("Read timed out"));
        assertThatThrownBy(() -> service.processTransfer(tx.getId())).isInstanceOf(RetryableTransferException.class);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.PENDING);
        verify(accounts, never()).credit(eq(from), any(), anyString());
    }

    @Test
    void retryAfterInDoubtCreditRepeatsTheSameKeysAndCompletes() {
        when(accounts.credit(eq(to), eq(amount), anyString()))
                .thenThrow(new ResourceAccessException("Read timed out"))
                .thenReturn(view(to, "USD"));
        assertThatThrownBy(() -> service.processTransfer(tx.getId())).isInstanceOf(RetryableTransferException.class);

        service.processTransfer(tx.getId()); // Kafka redelivery

        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.COMPLETED);
        // The debit was sent twice with the SAME key: account-service applies it once.
        verify(accounts, times(2)).debit(from, amount, tx.getId() + ":debit");
        verify(accounts, times(2)).credit(to, amount, tx.getId() + ":credit");
    }

    @Test
    void businessRejectionOfCreditIsCompensated() {
        when(accounts.credit(eq(to), eq(amount), anyString())).thenThrow(new AccountOperationException("Account frozen", 422));
        service.processTransfer(tx.getId());
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.COMPENSATED);
        verify(accounts).credit(from, amount, tx.getId() + ":reverse-debit");
    }

    @Test
    void reversalInDoubtIsRetriedNotAbandoned() {
        when(accounts.credit(eq(to), eq(amount), anyString())).thenThrow(new AccountOperationException("Account frozen", 422));
        when(accounts.credit(eq(from), eq(amount), anyString())).thenThrow(breakerOpen());
        assertThatThrownBy(() -> service.processTransfer(tx.getId())).isInstanceOf(RetryableTransferException.class);
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.PENDING);
    }

    @Test
    void rejectedReversalNeedsReview() {
        when(accounts.credit(eq(to), eq(amount), anyString())).thenThrow(new AccountOperationException("Account frozen", 422));
        when(accounts.credit(eq(from), eq(amount), anyString())).thenThrow(new AccountOperationException("Account closed", 422));
        service.processTransfer(tx.getId());
        assertThat(tx.getStatus()).isEqualTo(TransactionStatus.NEEDS_REVIEW);
    }

    @Test
    void losingTheOptimisticLockRaceIsNotAnError() {
        when(store.finish(any())).thenThrow(new ObjectOptimisticLockingFailureException(Transaction.class, tx.getId()));
        service.processTransfer(tx.getId()); // no exception: another worker recorded the outcome
    }

    @Test
    void unknownTransactionIsNotRetryable() {
        UUID missing = UUID.randomUUID();
        when(store.find(missing)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.processTransfer(missing)).isInstanceOf(TransactionNotFoundException.class);
    }

    // ------------------------------------------------------------ sync single-leg

    @Test
    void depositCompletesSynchronouslyAndPublishesOutcome() {
        when(store.save(any())).thenAnswer(inv -> inv.getArgument(0));
        Transaction deposit = service.deposit("d1", to, amount);
        assertThat(deposit.getStatus()).isEqualTo(TransactionStatus.COMPLETED);
        verify(store).finish(deposit);
    }

    @Test
    void openBreakerOnWithdrawalFailsFastBecauseNothingWasSent() {
        when(accounts.debit(eq(from), eq(amount), anyString())).thenThrow(breakerOpen());
        Transaction w = service.withdraw("w1", from, amount);
        assertThat(w.getStatus()).isEqualTo(TransactionStatus.FAILED);
        assertThat(w.getFailureReason()).contains("circuit open");
    }
}
