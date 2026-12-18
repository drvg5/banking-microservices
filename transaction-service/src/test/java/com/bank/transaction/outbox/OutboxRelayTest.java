package com.bank.transaction.outbox;

import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OutboxRelayTest {

    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private final OutboxRepository repository = mock(OutboxRepository.class);
    private final OutboxRelay relay = new OutboxRelay(repository, kafka, 100, Duration.ofSeconds(1), Duration.ofDays(7));

    private static OutboxEvent event(String key) {
        return new OutboxEvent(UUID.randomUUID(), "Transaction", UUID.randomUUID(), "TransactionCompleted",
                "banking.transactions.events", key, "{\"k\":\"" + key + "\"}");
    }

    private static CompletableFuture<SendResult<String, String>> acked() {
        return CompletableFuture.completedFuture(null);
    }

    @Test
    void publishesInOrderAndMarksOnlyAckedRowsPublished() {
        var e1 = event("a");
        var e2 = event("b");
        when(repository.lockNextBatch(100)).thenReturn(List.of(e1, e2));
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(acked());

        assertThat(relay.publishPending()).isEqualTo(2);

        var order = inOrder(kafka);
        order.verify(kafka).send("banking.transactions.events", "a", e1.getPayload());
        order.verify(kafka).send("banking.transactions.events", "b", e2.getPayload());
        assertThat(e1.getPublishedAt()).isNotNull();
        assertThat(e2.getPublishedAt()).isNotNull();
    }

    @Test
    void stopsAtFirstFailureSoLaterEventsCannotOvertakeIt() {
        var e1 = event("a");
        var e2 = event("b");
        var e3 = event("c");
        when(repository.lockNextBatch(100)).thenReturn(List.of(e1, e2, e3));
        when(kafka.send(anyString(), eq("a"), anyString())).thenReturn(acked());
        when(kafka.send(anyString(), eq("b"), anyString()))
                .thenReturn(CompletableFuture.failedFuture(new TimeoutException("broker down")));

        assertThat(relay.publishPending()).isEqualTo(1);

        assertThat(e1.getPublishedAt()).isNotNull();
        assertThat(e2.getPublishedAt()).isNull();          // stays in the outbox, retried next poll
        assertThat(e2.getAttempts()).isEqualTo(1);
        assertThat(e2.getLastError()).contains("broker down");
        verify(kafka, never()).send(anyString(), eq("c"), anyString());
    }
}
