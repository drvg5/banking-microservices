package com.bank.transaction.messaging;

import com.bank.transaction.domain.TransactionRepository;
import com.bank.transaction.events.Topics;
import com.bank.transaction.outbox.OutboxRepository;
import com.bank.transaction.service.RetryableTransferException;
import com.bank.transaction.service.TransactionNotFoundException;
import com.bank.transaction.service.TransactionService;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Proves the worker's error handling against a real (embedded) Kafka broker:
 * transient failures are redelivered, poison messages go straight to the dead-letter topic.
 * TransactionService is mocked; its own logic is covered by TransactionServiceTest.
 */
@SpringBootTest(properties = {
        "spring.kafka.bootstrap-servers=${spring.embedded.kafka.brokers}",
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration",
        "outbox.relay.enabled=false",
        "transfers.worker.initial-backoff=50ms",
        "transfers.worker.max-backoff=100ms",
        "transfers.worker.max-retries=3",
        "transfers.worker.concurrency=1",
        "kafka.topics.partitions=1"
})
@EmbeddedKafka(partitions = 1, topics = {Topics.TRANSFER_REQUESTED, Topics.TRANSFER_REQUESTED + ".DLT"})
class TransferWorkerKafkaTest {

    @MockitoBean TransactionService service;
    @MockitoBean TransactionRepository transactionRepository;
    @MockitoBean OutboxRepository outboxRepository;

    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired EmbeddedKafkaBroker broker;

    /** Reads the whole dead-letter topic and keeps the records whose value contains the marker. */
    private List<ConsumerRecord<String, String>> deadLetters(String marker, int expected) {
        Map<String, Object> props = KafkaTestUtils.consumerProps("dlt-reader-" + UUID.randomUUID(), "false", broker);
        props.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        try (Consumer<String, String> consumer = new DefaultKafkaConsumerFactory<String, String>(props).createConsumer()) {
            var partition = new TopicPartition(Topics.TRANSFER_REQUESTED + ".DLT", 0);
            consumer.assign(List.of(partition));
            consumer.seekToBeginning(List.of(partition));
            List<ConsumerRecord<String, String>> found = new ArrayList<>();
            long deadline = System.currentTimeMillis() + 10_000;
            while (found.size() < expected && System.currentTimeMillis() < deadline) {
                consumer.poll(Duration.ofMillis(200)).forEach(r -> {
                    if (r.value() != null && r.value().contains(marker)) {
                        found.add(r);
                    }
                });
            }
            return found;
        }
    }

    private static String message(UUID txId) {
        return """
                {"eventId":"%s","eventType":"TransferRequested","occurredAt":"2026-12-18T00:00:00Z","transactionId":"%s"}
                """.formatted(UUID.randomUUID(), txId);
    }

    @Test
    void transientFailureIsRedeliveredUntilItSucceeds() {
        UUID txId = UUID.randomUUID();
        doThrow(new RetryableTransferException("account-service down", null))
                .doThrow(new RetryableTransferException("account-service down", null))
                .doNothing()
                .when(service).processTransfer(txId);

        kafka.send(Topics.TRANSFER_REQUESTED, "acc-1", message(txId));

        verify(service, timeout(10_000).times(3)).processTransfer(txId);
        assertThat(deadLetters(txId.toString(), 1)).isEmpty();
    }

    @Test
    void exhaustedRetriesEndInTheDeadLetterTopic() {
        UUID txId = UUID.randomUUID();
        doThrow(new RetryableTransferException("account-service down", null)).when(service).processTransfer(txId);

        kafka.send(Topics.TRANSFER_REQUESTED, "acc-2", message(txId));

        var dead = deadLetters(txId.toString(), 1);
        assertThat(dead).hasSize(1);
        assertThat(dead.get(0).key()).isEqualTo("acc-2");
        // The DLT record carries the reason in headers, for whoever investigates it.
        assertThat(dead.get(0).headers().lastHeader("kafka_dlt-exception-message")).isNotNull();
        verify(service, times(4)).processTransfer(txId); // 1 delivery + 3 retries
    }

    @Test
    void poisonMessageGoesStraightToTheDeadLetterTopicWithoutRetries() {
        UUID txId = UUID.randomUUID();
        doThrow(new TransactionNotFoundException(txId)).when(service).processTransfer(txId);

        kafka.send(Topics.TRANSFER_REQUESTED, "acc-3", message(txId));
        String garbage = "this is not json " + UUID.randomUUID();
        kafka.send(Topics.TRANSFER_REQUESTED, "acc-3", garbage);

        assertThat(deadLetters(txId.toString(), 1)).hasSize(1);
        assertThat(deadLetters(garbage, 1)).hasSize(1);
        verify(service, times(1)).processTransfer(txId);
        verify(service, times(1)).processTransfer(any());
    }
}
