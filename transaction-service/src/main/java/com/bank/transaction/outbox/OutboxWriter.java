package com.bank.transaction.outbox;

import com.bank.transaction.domain.Transaction;
import com.bank.transaction.events.TransactionEvent;
import com.bank.transaction.events.TransferRequested;
import com.bank.transaction.events.Topics;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/**
 * Writes events to the outbox table. Propagation.MANDATORY makes the pattern impossible to misuse:
 * calling it outside a transaction throws, so an event can never be saved without the state
 * change it describes (or the other way round).
 */
@Component
@Transactional(propagation = Propagation.MANDATORY)
public class OutboxWriter {

    private final OutboxRepository repository;
    private final ObjectMapper mapper;

    public OutboxWriter(OutboxRepository repository, ObjectMapper mapper) {
        this.repository = repository;
        this.mapper = mapper;
    }

    /** Keyed by SOURCE account: transfers out of one account run one at a time, in order. */
    public void transferRequested(Transaction tx) {
        UUID eventId = UUID.randomUUID();
        var event = new TransferRequested(eventId, TransferRequested.TYPE, Instant.now(), tx.getId());
        save(eventId, tx, TransferRequested.TYPE, Topics.TRANSFER_REQUESTED, tx.getFromAccountId().toString(), event);
    }

    /** Keyed by transaction id: all events of one transaction land on one partition, in order. */
    public void transactionFinished(Transaction tx) {
        UUID eventId = UUID.randomUUID();
        var event = TransactionEvent.of(eventId, tx);
        save(eventId, tx, event.eventType(), Topics.TRANSACTION_EVENTS, tx.getId().toString(), event);
    }

    private void save(UUID eventId, Transaction tx, String type, String topic, String key, Object event) {
        try {
            repository.save(new OutboxEvent(eventId, "Transaction", tx.getId(), type, topic, key,
                    mapper.writeValueAsString(event)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize " + type, e);
        }
    }
}
