package com.bank.transaction.service;

import com.bank.transaction.client.AccountClient;
import com.bank.transaction.client.AccountClient.AccountView;
import com.bank.transaction.client.AccountOperationException;
import com.bank.transaction.domain.Transaction;
import com.bank.transaction.domain.TransactionRepository;
import com.bank.transaction.domain.TransactionType;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Money movement.
 *
 * TRANSFERS are asynchronous (Stage 2):
 *   1. requestTransfer: save a PENDING row + a TransferRequested outbox event in ONE local transaction,
 *      answer 202. No call to account-service, so transfers are accepted even while it is down.
 *   2. The outbox relay publishes the event to Kafka.
 *   3. The transfer worker consumes it and calls processTransfer, which does debit -> credit.
 *      If account-service is unavailable it throws RetryableTransferException and Kafka redelivers
 *      later. Re-running is safe: each step has a deterministic idempotency key.
 *   4. The outcome is saved together with a TransactionEvent outbox row, for other services.
 *
 * DEPOSITS and WITHDRAWALS stay synchronous (Stage 1 behaviour): a cash machine needs an answer now.
 * Their outcomes are published as events too.
 *
 * Failure classification from Stage 1 still applies:
 *  - REJECTED      account-service said no (4xx). Definitive: fail, or compensate an earlier step.
 *  - NOT ATTEMPTED breaker open / bulkhead full. Sync: fail fast. Async: just try again later.
 *  - IN DOUBT      timeout / 5xx after retries. Never compensate; repeat the same step with the same key.
 */
@Service
public class TransactionService {

    private static final Logger log = LoggerFactory.getLogger(TransactionService.class);

    private final TransactionStore store;
    private final TransactionRepository repository;
    private final AccountClient accounts;

    public TransactionService(TransactionStore store, TransactionRepository repository, AccountClient accounts) {
        this.store = store;
        this.repository = repository;
        this.accounts = accounts;
    }

    // ---------------------------------------------------------------- async transfers

    public Transaction requestTransfer(String idempotencyKey, UUID from, UUID to, BigDecimal amount, String currency) {
        var existing = store.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return existing.get(); // client retry: same transaction, never a second transfer
        }
        if (from.equals(to)) {
            throw new IllegalArgumentException("Cannot transfer to the same account");
        }
        try {
            return store.accept(new Transaction(idempotencyKey, TransactionType.TRANSFER, from, to, amount, currency));
        } catch (DataIntegrityViolationException concurrentDuplicate) {
            // Two requests with the same key raced; the unique constraint let exactly one in.
            return store.findByIdempotencyKey(idempotencyKey).orElseThrow(() -> concurrentDuplicate);
        }
    }

    /**
     * Called by the Kafka worker. Must be safe to run any number of times for the same transaction:
     * Kafka delivers at-least-once, and the outbox relay may publish the same event twice.
     */
    public void processTransfer(UUID transactionId) {
        Transaction tx = store.find(transactionId).orElseThrow(() -> new TransactionNotFoundException(transactionId));
        if (tx.isFinished()) {
            log.info("Transfer {} already {}, ignoring duplicate delivery", transactionId, tx.getStatus());
            return;
        }
        try {
            execute(tx);
        } catch (OptimisticLockingFailureException anotherWorkerFinishedIt) {
            // A redelivered copy was processed concurrently (e.g. during a consumer rebalance) and won.
            // Both ran the same idempotent steps, so no money moved twice; only one outcome was recorded.
            log.info("Transfer {} was finished by another worker", transactionId);
        }
    }

    private void execute(Transaction tx) {
        String id = tx.getId().toString();
        UUID from = tx.getFromAccountId();
        UUID to = tx.getToAccountId();

        // Validate. Done here rather than in the HTTP request, so accepting a transfer doesn't
        // depend on account-service being up.
        AccountView source;
        AccountView target;
        try {
            source = accounts.get(from);
            target = accounts.get(to);
        } catch (AccountOperationException rejected) {
            fail(tx, rejected.getMessage());
            return;
        } catch (RuntimeException unavailable) {
            throw retryLater(tx, "Accounts not validated yet", unavailable);
        }
        if (!source.currency().equals(tx.getCurrency()) || !target.currency().equals(tx.getCurrency())) {
            fail(tx, "Currency mismatch: transfer in " + tx.getCurrency() + ", accounts in "
                    + source.currency() + " -> " + target.currency());
            return;
        }

        // Step 1: debit the source.
        try {
            accounts.debit(from, tx.getAmount(), id + ":debit");
        } catch (AccountOperationException rejected) {
            fail(tx, rejected.getMessage());
            return;
        } catch (RuntimeException notDoneOrInDoubt) {
            throw retryLater(tx, "Debit not confirmed", notDoneOrInDoubt);
        }

        // Step 2: credit the target. The debit is known to be applied.
        try {
            accounts.credit(to, tx.getAmount(), id + ":credit");
        } catch (AccountOperationException rejected) {
            compensate(tx, rejected);
            return;
        } catch (RuntimeException notDoneOrInDoubt) {
            // Never reverse the debit here: if the credit landed, that would create money.
            throw retryLater(tx, "Debit applied, credit not confirmed", notDoneOrInDoubt);
        }
        tx.complete();
        store.finish(tx);
    }

    /** Only called after a DEFINITIVE rejection of the credit, so the debit is the only applied step. */
    private void compensate(Transaction tx, AccountOperationException cause) {
        try {
            accounts.credit(tx.getFromAccountId(), tx.getAmount(), tx.getId() + ":reverse-debit");
        } catch (AccountOperationException reversalRejected) {
            log.error("Reversal rejected for tx {}: manual review required", tx.getId(), reversalRejected);
            tx.needsReview("Credit failed (" + cause.getMessage() + ") and reversal was rejected: "
                    + reversalRejected.getMessage());
            store.finish(tx);
            return;
        } catch (RuntimeException reversalInDoubt) {
            // On redelivery the credit is rejected again and the reversal re-sent with the SAME key.
            throw retryLater(tx, "Credit rejected, reversal not confirmed", reversalInDoubt);
        }
        tx.compensated("Credit failed and debit was reversed: " + cause.getMessage());
        store.finish(tx);
    }

    private void fail(Transaction tx, String reason) {
        tx.fail(reason);
        store.finish(tx);
    }

    private RetryableTransferException retryLater(Transaction tx, String what, RuntimeException cause) {
        String reason = what + " (" + cause.getClass().getSimpleName() + "), will retry";
        log.warn("Transfer {}: {}", tx.getId(), reason);
        tx.markInDoubt(reason);
        store.save(tx);
        return new RetryableTransferException(reason, cause);
    }

    // ---------------------------------------------------------------- sync deposits / withdrawals

    public Transaction deposit(String idempotencyKey, UUID accountId, BigDecimal amount) {
        return singleLeg(idempotencyKey, TransactionType.DEPOSIT, accountId, amount);
    }

    public Transaction withdraw(String idempotencyKey, UUID accountId, BigDecimal amount) {
        return singleLeg(idempotencyKey, TransactionType.WITHDRAWAL, accountId, amount);
    }

    private Transaction singleLeg(String idempotencyKey, TransactionType type, UUID accountId, BigDecimal amount) {
        var existing = store.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return existing.get();
        }
        AccountView account = accounts.get(accountId);
        UUID from = type == TransactionType.WITHDRAWAL ? accountId : null;
        UUID to = type == TransactionType.DEPOSIT ? accountId : null;
        Transaction tx = store.save(new Transaction(idempotencyKey, type, from, to, amount, account.currency()));
        String operationId = tx.getId() + ":" + type.name().toLowerCase();
        try {
            if (type == TransactionType.DEPOSIT) {
                accounts.credit(accountId, amount, operationId);
            } else {
                accounts.debit(accountId, amount, operationId);
            }
            tx.complete();
        } catch (AccountOperationException | CallNotPermittedException | BulkheadFullException definitive) {
            tx.fail(reason(definitive));
        } catch (RuntimeException inDoubt) {
            tx.markInDoubt(type + " outcome unknown (" + inDoubt.getClass().getSimpleName() + "), awaiting recovery");
            return store.save(tx);
        }
        return store.finish(tx);
    }

    private static String reason(RuntimeException ex) {
        if (ex instanceof CallNotPermittedException) {
            return "account-service unavailable (circuit open), nothing was moved";
        }
        if (ex instanceof BulkheadFullException) {
            return "account-service overloaded (bulkhead full), nothing was moved";
        }
        return ex.getMessage();
    }

    // ---------------------------------------------------------------- queries

    public Transaction get(UUID id) {
        return repository.findById(id).orElseThrow(() -> new TransactionNotFoundException(id));
    }

    public List<Transaction> history(UUID accountId) {
        return repository.findByAccount(accountId);
    }
}
