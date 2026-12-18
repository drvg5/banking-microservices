package com.bank.transaction.messaging;

import com.bank.transaction.events.Topics;
import com.bank.transaction.service.RetryableTransferException;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.transaction.CannotCreateTransactionException;

import java.time.Duration;

@Configuration
public class KafkaConfig {

    private static final Logger log = LoggerFactory.getLogger(KafkaConfig.class);

    // Topics are declared by the service that owns them (KafkaAdmin creates them at startup).
    // The broker's auto-create is OFF, so a typo in a topic name fails loudly instead of
    // silently creating a new topic nobody reads.
    // Partitions = the maximum consumer parallelism per group. Replicas: 1 locally; 3 in production,
    // with min.insync.replicas=2 and acks=all, so an acknowledged write survives losing a broker.

    @Bean
    NewTopic transferRequestedTopic(@Value("${kafka.topics.partitions:3}") int partitions,
                                    @Value("${kafka.topics.replicas:1}") int replicas) {
        return TopicBuilder.name(Topics.TRANSFER_REQUESTED).partitions(partitions).replicas(replicas).build();
    }

    /** Same partition count as the source: the recoverer keeps the original partition number. */
    @Bean
    NewTopic transferRequestedDeadLetterTopic(@Value("${kafka.topics.partitions:3}") int partitions,
                                              @Value("${kafka.topics.replicas:1}") int replicas) {
        return TopicBuilder.name(Topics.TRANSFER_REQUESTED + ".DLT").partitions(partitions).replicas(replicas).build();
    }

    @Bean
    NewTopic transactionEventsTopic(@Value("${kafka.topics.partitions:3}") int partitions,
                                    @Value("${kafka.topics.replicas:1}") int replicas) {
        return TopicBuilder.name(Topics.TRANSACTION_EVENTS).partitions(partitions).replicas(replicas).build();
    }

    /**
     * What happens when the transfer worker throws:
     *  - Retryable (account-service unavailable, DB blip): redeliver with exponential backoff.
     *    These are BLOCKING retries: the partition waits, which keeps per-account order.
     *  - Anything else (unparseable message, unknown transaction, bug): no point retrying.
     *  - Out of retries, or not retryable: publish to banking.transfers.requested.DLT and move on,
     *    so one poison message can't block the partition forever. The transaction stays PENDING.
     *
     * Opt-in classification (defaultFalse): only exceptions we KNOW are transient are retried.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template,
                                          @Value("${transfers.worker.max-retries:6}") int maxRetries,
                                          @Value("${transfers.worker.initial-backoff:1s}") Duration initial,
                                          @Value("${transfers.worker.max-backoff:30s}") Duration max) {
        // Explicit "<topic>.DLT", same partition. Don't rely on the library default: it has changed
        // between Spring Kafka versions, and our broker won't auto-create a topic with a new name.
        var recoverer = new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(record.topic() + ".DLT", record.partition()));
        var backOff = new ExponentialBackOffWithMaxRetries(maxRetries);
        backOff.setInitialInterval(initial.toMillis());
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(max.toMillis());

        var handler = new DefaultErrorHandler(recoverer, backOff);
        handler.defaultFalse();
        handler.addRetryableExceptions(RetryableTransferException.class, TransientDataAccessException.class,
                CannotCreateTransactionException.class);
        handler.setRetryListeners((record, ex, attempt) ->
                log.info("Delivery attempt {} failed for {}-{}@{}: {}", attempt, record.topic(), record.partition(),
                        record.offset(), ex.getCause() != null ? ex.getCause().getMessage() : ex.getMessage()));
        return handler;
    }
}
