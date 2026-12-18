package com.bank.notification.domain;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.util.UUID;

public interface ProcessedEventRepository extends Repository<ProcessedEvent, UUID> {

    /**
     * Returns 1 if this is the first time we see the event, 0 if it's a duplicate.
     * ON CONFLICT DO NOTHING makes check-and-insert atomic, so two consumers racing on the same
     * event can't both "win" (SELECT-then-INSERT would have exactly that race).
     */
    @Modifying
    @Query(value = """
            INSERT INTO processed_events (event_id, event_type, processed_at)
            VALUES (:eventId, :eventType, now())
            ON CONFLICT (event_id) DO NOTHING
            """, nativeQuery = true)
    int markProcessed(@Param("eventId") UUID eventId, @Param("eventType") String eventType);

    long count();
}
