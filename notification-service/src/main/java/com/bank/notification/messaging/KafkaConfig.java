package com.bank.notification.messaging;

import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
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

@Configuration
public class KafkaConfig {

    /** The consumer owns its dead-letter topic; the producer owns the main topic. */
    @Bean
    NewTopic transactionEventsDeadLetterTopic(@Value("${kafka.topics.partitions:3}") int partitions,
                                              @Value("${kafka.topics.replicas:1}") int replicas) {
        return TopicBuilder.name("banking.transactions.events.DLT").partitions(partitions).replicas(replicas).build();
    }

    /** Retry DB blips with backoff; anything else (e.g. a malformed event) goes straight to the DLT. */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> template) {
        var backOff = new ExponentialBackOffWithMaxRetries(5);
        backOff.setInitialInterval(500);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(10_000);
        var handler = new DefaultErrorHandler(new DeadLetterPublishingRecoverer(template,
                (record, ex) -> new TopicPartition(record.topic() + ".DLT", record.partition())), backOff);
        handler.defaultFalse();
        handler.addRetryableExceptions(TransientDataAccessException.class, CannotCreateTransactionException.class);
        return handler;
    }
}
