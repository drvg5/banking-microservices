package com.bank.transaction.service;

import com.bank.transaction.domain.Transaction;
import com.bank.transaction.domain.TransactionRepository;
import com.bank.transaction.outbox.OutboxWriter;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

/**
 * Every write of a Transaction goes through here, in short local DB transactions.
 * Where a write is worth telling the world about, the outbox row is written in the SAME transaction.
 * No remote calls happen in here: those stay outside, in TransactionService.
 */
@Component
public class TransactionStore {

    private final TransactionRepository repository;
    private final OutboxWriter outbox;

    public TransactionStore(TransactionRepository repository, OutboxWriter outbox) {
        this.repository = repository;
        this.outbox = outbox;
    }

    /** Accept a transfer: the PENDING row and the "please execute it" event commit together. */
    @Transactional
    public Transaction accept(Transaction tx) {
        Transaction saved = repository.save(tx);
        outbox.transferRequested(saved);
        return saved;
    }

    /** Record a final outcome together with the event that announces it. */
    @Transactional
    public Transaction finish(Transaction tx) {
        if (!tx.isFinished()) {
            throw new IllegalStateException("Transaction " + tx.getId() + " is not finished");
        }
        Transaction saved = repository.save(tx);
        outbox.transactionFinished(saved);
        return saved;
    }

    /** Intermediate state (created, or still in doubt): nothing to announce yet. */
    @Transactional
    public Transaction save(Transaction tx) {
        return repository.save(tx);
    }

    @Transactional(readOnly = true)
    public Optional<Transaction> find(UUID id) {
        return repository.findById(id);
    }

    @Transactional(readOnly = true)
    public Optional<Transaction> findByIdempotencyKey(String key) {
        return repository.findByIdempotencyKey(key);
    }
}
