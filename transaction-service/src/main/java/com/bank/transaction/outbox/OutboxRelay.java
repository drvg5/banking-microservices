package com.bank.transaction.outbox;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Polling publisher: moves committed outbox rows to Kafka.
 *
 * Guarantee: AT-LEAST-ONCE. A row is marked published only after the broker acknowledged it
 * (acks=all). If we crash between the ack and the commit, the row is sent again on the next poll,
 * which is why every consumer must be idempotent.
 *
 * This does hold DB row locks while waiting for Kafka, which Stage 1 told us not to do on request
 * threads. Here it's a single background thread, a small batch, and short producer timeouts
 * (max.block.ms / delivery.timeout.ms), so the lock time is bounded.
 */
@Component
@ConditionalOnProperty(name = "outbox.relay.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);

    private final OutboxRepository repository;
    private final KafkaTemplate<String, String> kafka;
    private final int batchSize;
    private final Duration sendTimeout;
    private final Duration retention;

    public OutboxRelay(OutboxRepository repository, KafkaTemplate<String, String> kafka,
                       @Value("${outbox.relay.batch-size:100}") int batchSize,
                       @Value("${outbox.relay.send-timeout:10s}") Duration sendTimeout,
                       @Value("${outbox.retention:7d}") Duration retention) {
        this.repository = repository;
        this.kafka = kafka;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
        this.retention = retention;
    }

    @Scheduled(fixedDelayString = "${outbox.relay.poll-interval-ms:200}")
    @Transactional
    public int publishPending() {
        List<OutboxEvent> batch = repository.lockNextBatch(batchSize);
        int published = 0;
        for (OutboxEvent event : batch) {
            try {
                kafka.send(event.getTopic(), event.getMessageKey(), event.getPayload())
                        .get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
                event.markPublished();
                published++;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                event.recordFailure(e);
                break;
            } catch (ExecutionException | TimeoutException | RuntimeException e) {
                // Stop at the first failure. Carrying on would publish later events before this one
                // and break per-key ordering. Kafka is probably down anyway; the next poll retries.
                Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
                log.warn("Outbox publish failed for event {} ({}), will retry", event.getId(), event.getEventType(), cause);
                event.recordFailure(cause);
                break;
            }
        }
        if (published > 0) {
            log.debug("Published {} outbox events", published);
        }
        return published;
    }

    /** Published rows are only useful for debugging; don't let the table grow forever. */
    @Scheduled(fixedDelayString = "${outbox.cleanup-interval-ms:3600000}")
    @Transactional
    public void deleteOldPublished() {
        int deleted = repository.deletePublishedBefore(Instant.now().minus(retention));
        if (deleted > 0) {
            log.info("Deleted {} published outbox events older than {}", deleted, retention);
        }
    }
}
