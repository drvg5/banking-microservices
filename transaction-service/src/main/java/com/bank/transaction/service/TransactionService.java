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
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Orchestrates money movement by calling account-service over REST.
 *
 * There is no @Transactional around the flow: a local DB transaction cannot roll back a remote call.
 * Each step is persisted on its own, and every failure is classified before we react to it:
 *
 *  - REJECTED      account-service said no (4xx: insufficient funds, frozen). Definitive.
 *  - NOT ATTEMPTED circuit open or bulkhead full. The request never left this JVM. Definitive.
 *  - IN DOUBT      timeout or 5xx after all retries. The step may or may not have been applied.
 *
 * The golden rule: only compensate a step you KNOW succeeded, in response to a failure you KNOW is
 * definitive. For in-doubt failures, the safe move is to retry the same step with the same
 * idempotency key later, never to guess. (Stage 3 adds the recovery process that does that.)
 */
@Service
public class TransactionService {

    private static final Logger log = LoggerFactory.getLogger(TransactionService.class);

    private final TransactionRepository repository;
    private final AccountClient accounts;

    public TransactionService(TransactionRepository repository, AccountClient accounts) {
        this.repository = repository;
        this.accounts = accounts;
    }

    public Transaction transfer(String idempotencyKey, UUID from, UUID to, BigDecimal amount) {
        var existing = repository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return existing.get(); // client retry: return the original outcome, never move money twice
        }
        if (from.equals(to)) {
            throw new IllegalArgumentException("Cannot transfer to the same account");
        }

        // Read-only pre-checks. If account-service is down these throw, the caller gets a fast 503,
        // and no transaction row is created, so the client can retry with the same key.
        AccountView source = accounts.get(from);
        AccountView target = accounts.get(to);
        if (!source.currency().equals(target.currency())) {
            throw new IllegalArgumentException("Currency mismatch: " + source.currency() + " -> " + target.currency());
        }

        Transaction tx = repository.save(new Transaction(idempotencyKey, TransactionType.TRANSFER,
                from, to, amount, source.currency()));
        String id = tx.getId().toString();

        // Step 1: debit the source.
        try {
            accounts.debit(from, amount, id + ":debit");
        } catch (AccountOperationException | CallNotPermittedException | BulkheadFullException definitive) {
            tx.fail(reason(definitive));
            return repository.save(tx);
        } catch (RuntimeException inDoubt) {
            log.warn("Debit outcome unknown for tx {}", id, inDoubt);
            tx.markInDoubt("Debit outcome unknown (" + inDoubt.getClass().getSimpleName() + "), awaiting recovery");
            return repository.save(tx);
        }

        // Step 2: credit the target. The debit is known to be applied.
        try {
            accounts.credit(to, amount, id + ":credit");
            tx.complete();
        } catch (AccountOperationException rejected) {
            // Definitive business rejection (e.g. target frozen): safe to compensate.
            compensate(tx, from, amount, rejected);
        } catch (RuntimeException notDoneOrInDoubt) {
            // Breaker open, or timeout: account-service is unhealthy. A compensating call would go to
            // the same unhealthy service, and if the credit actually landed it would create money.
            // Leave it PENDING for recovery to finish the credit with the same key.
            log.warn("Credit outcome unknown for tx {}, debit applied", id, notDoneOrInDoubt);
            tx.markInDoubt("Debit applied, credit not confirmed (" + notDoneOrInDoubt.getClass().getSimpleName()
                    + "), awaiting recovery");
        }
        return repository.save(tx);
    }

    private void compensate(Transaction tx, UUID from, BigDecimal amount, RuntimeException cause) {
        try {
            accounts.credit(from, amount, tx.getId() + ":reverse-debit");
            tx.compensated("Credit failed and debit was reversed: " + cause.getMessage());
        } catch (RuntimeException compensationFailure) {
            log.error("Compensation failed for tx {}: manual review required", tx.getId(), compensationFailure);
            tx.needsReview("Credit failed and reversal failed: " + compensationFailure.getMessage());
        }
    }

    public Transaction deposit(String idempotencyKey, UUID accountId, BigDecimal amount) {
        return singleLeg(idempotencyKey, TransactionType.DEPOSIT, accountId, amount);
    }

    public Transaction withdraw(String idempotencyKey, UUID accountId, BigDecimal amount) {
        return singleLeg(idempotencyKey, TransactionType.WITHDRAWAL, accountId, amount);
    }

    private Transaction singleLeg(String idempotencyKey, TransactionType type, UUID accountId, BigDecimal amount) {
        var existing = repository.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            return existing.get();
        }
        AccountView account = accounts.get(accountId);
        UUID from = type == TransactionType.WITHDRAWAL ? accountId : null;
        UUID to = type == TransactionType.DEPOSIT ? accountId : null;
        Transaction tx = repository.save(new Transaction(idempotencyKey, type, from, to, amount, account.currency()));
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
        }
        return repository.save(tx);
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

    public Transaction get(UUID id) {
        return repository.findById(id).orElseThrow(() -> new TransactionNotFoundException(id));
    }

    public List<Transaction> history(UUID accountId) {
        return repository.findByAccount(accountId);
    }
}
