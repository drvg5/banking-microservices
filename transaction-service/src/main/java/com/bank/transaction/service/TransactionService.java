package com.bank.transaction.service;

import com.bank.transaction.client.AccountClient;
import com.bank.transaction.client.AccountClient.AccountView;
import com.bank.transaction.client.AccountOperationException;
import com.bank.transaction.domain.Transaction;
import com.bank.transaction.domain.TransactionRepository;
import com.bank.transaction.domain.TransactionType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Orchestrates money movement by calling account-service over REST.
 *
 * Note what is NOT here: a @Transactional around the whole flow. A local DB transaction
 * cannot roll back a remote call, so each step is persisted on its own and failures are
 * handled with an explicit compensating action. This is a hand-rolled, synchronous
 * "saga" and its weak spots (crash between steps, slow downstream) are what Stages 1-3 fix.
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

        AccountView source = accounts.get(from);
        AccountView target = accounts.get(to);
        if (!source.currency().equals(target.currency())) {
            throw new IllegalArgumentException("Currency mismatch: " + source.currency() + " -> " + target.currency());
        }

        Transaction tx = repository.save(new Transaction(idempotencyKey, TransactionType.TRANSFER,
                from, to, amount, source.currency()));

        try {
            accounts.debit(from, amount);
        } catch (AccountOperationException ex) {
            tx.fail(ex.getMessage());
            return repository.save(tx);
        }

        try {
            accounts.credit(to, amount);
            tx.complete();
        } catch (RuntimeException creditFailure) {
            log.warn("Credit leg failed for tx {}, reversing debit", tx.getId(), creditFailure);
            try {
                accounts.credit(from, amount);
                tx.compensated("Credit failed and debit was reversed: " + creditFailure.getMessage());
            } catch (RuntimeException compensationFailure) {
                log.error("Compensation failed for tx {}: manual review required", tx.getId(), compensationFailure);
                tx.needsReview("Credit failed and reversal failed: " + compensationFailure.getMessage());
            }
        }
        return repository.save(tx);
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
        try {
            if (type == TransactionType.DEPOSIT) {
                accounts.credit(accountId, amount);
            } else {
                accounts.debit(accountId, amount);
            }
            tx.complete();
        } catch (AccountOperationException ex) {
            tx.fail(ex.getMessage());
        }
        return repository.save(tx);
    }

    public Transaction get(UUID id) {
        return repository.findById(id).orElseThrow(() -> new TransactionNotFoundException(id));
    }

    public List<Transaction> history(UUID accountId) {
        return repository.findByAccount(accountId);
    }
}
