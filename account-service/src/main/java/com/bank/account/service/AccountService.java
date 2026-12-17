package com.bank.account.service;

import com.bank.account.api.AccountDtos.OpenAccountRequest;
import com.bank.account.client.CustomerClient;
import com.bank.account.domain.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.util.List;
import java.util.UUID;

@Service
public class AccountService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final AccountRepository repository;
    private final AccountOperationRepository operations;
    private final CustomerClient customerClient;
    private final TransactionTemplate tx;

    public AccountService(AccountRepository repository, AccountOperationRepository operations,
                          CustomerClient customerClient, TransactionTemplate tx) {
        this.repository = repository;
        this.operations = operations;
        this.customerClient = customerClient;
        this.tx = tx;
    }

    /**
     * Deliberately NOT @Transactional: the remote call happens first, outside any DB transaction.
     * Holding a pooled connection open while waiting on the network is how one slow dependency
     * exhausts your connection pool (Stage 0 had this bug).
     */
    public Account open(OpenAccountRequest request) {
        // Cross-service validation: the customer must exist in customer-service.
        customerClient.getCustomer(request.customerId());
        return repository.save(new Account(nextAccountNumber(), request.customerId(),
                request.type(), request.currency()));
    }

    @Transactional(readOnly = true)
    public Account get(UUID id) {
        return repository.findById(id).orElseThrow(() -> new AccountNotFoundException(id));
    }

    @Transactional(readOnly = true)
    public List<Account> byCustomer(UUID customerId) {
        return repository.findByCustomerId(customerId);
    }

    public Account debit(UUID id, BigDecimal amount, String operationId) {
        return apply(id, OperationType.DEBIT, amount, operationId);
    }

    public Account credit(UUID id, BigDecimal amount, String operationId) {
        return apply(id, OperationType.CREDIT, amount, operationId);
    }

    /**
     * Idempotent balance change. The balance update and the operation record commit in ONE local
     * transaction, so "applied" and "recorded" can never disagree.
     *
     * Race: a caller's timeout fires, it retries, and the original request is still running. Both
     * miss the lookup; the primary key on operation_id lets exactly one insert win. The loser gets a
     * constraint violation, and we answer it with the winner's result instead of an error.
     */
    private Account apply(UUID id, OperationType type, BigDecimal amount, String operationId) {
        try {
            return tx.execute(status -> applyOnce(id, type, amount, operationId));
        } catch (DataIntegrityViolationException concurrentDuplicate) {
            return tx.execute(status -> replay(id, type, amount, operationId));
        }
    }

    private Account applyOnce(UUID id, OperationType type, BigDecimal amount, String operationId) {
        if (operations.existsById(operationId)) {
            return replay(id, type, amount, operationId);
        }
        Account account = get(id);
        if (type == OperationType.DEBIT) {
            account.debit(amount);
        } else {
            account.credit(amount);
        }
        operations.saveAndFlush(new AccountOperation(operationId, id, type, amount));
        return repository.saveAndFlush(account);
    }

    private Account replay(UUID id, OperationType type, BigDecimal amount, String operationId) {
        AccountOperation previous = operations.findById(operationId).orElseThrow();
        if (!previous.matches(id, type, amount)) {
            throw new IdempotencyKeyReuseException(operationId);
        }
        return get(id);
    }

    @Transactional
    public Account changeStatus(UUID id, AccountStatus status) {
        Account account = get(id);
        account.changeStatus(status);
        return account;
    }

    private String nextAccountNumber() {
        String number;
        do {
            number = String.format("%010d", RANDOM.nextLong(10_000_000_000L));
        } while (repository.existsByAccountNumber(number));
        return number;
    }
}
