package com.bank.notification.service;

import com.bank.notification.domain.Notification;
import com.bank.notification.domain.NotificationRepository;
import com.bank.notification.domain.ProcessedEventRepository;
import com.bank.notification.messaging.TransactionEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyIterable;
import static org.mockito.Mockito.*;

class NotificationServiceTest {

    private final NotificationRepository notifications = mock(NotificationRepository.class);
    private final ProcessedEventRepository processed = mock(ProcessedEventRepository.class);
    private final NotificationService service = new NotificationService(notifications, processed);

    private final UUID from = UUID.randomUUID();
    private final UUID to = UUID.randomUUID();

    private TransactionEvent transfer(String status) {
        return new TransactionEvent(1, UUID.randomUUID(), "TransactionCompleted", Instant.now(), UUID.randomUUID(),
                "TRANSFER", status, from, to, new BigDecimal("30.0000"), "USD", null);
    }

    @Test
    void firstDeliveryCreatesNotificationsForBothSides() {
        when(processed.markProcessed(any(), any())).thenReturn(1);
        service.handle(transfer("COMPLETED"));
        verify(notifications).saveAll(argThat((List<Notification> list) ->
                list.size() == 2
                        && list.get(0).getAccountId().equals(from) && list.get(0).getMessage().startsWith("You sent 30 USD")
                        && list.get(1).getAccountId().equals(to) && list.get(1).getMessage().startsWith("You received 30 USD")));
    }

    @Test
    void duplicateDeliveryIsIgnored() {
        when(processed.markProcessed(any(), any())).thenReturn(0); // already in processed_events
        service.handle(transfer("COMPLETED"));
        verify(notifications, never()).saveAll(anyIterable());
    }

    @Test
    void unknownStatusFromANewerProducerIsIgnoredNotFailed() {
        assertThat(NotificationService.messagesFor(transfer("SCHEDULED"))).isEmpty();
    }

    @Test
    void tolerantReaderIgnoresFieldsItDoesNotKnow() throws Exception {
        ObjectMapper mapper = JsonMapper.builder().findAndAddModules().build();
        String json = """
                {"schemaVersion":1,"eventId":"%s","eventType":"TransactionFailed","occurredAt":"2026-12-18T00:00:00Z",
                 "transactionId":"%s","type":"TRANSFER","status":"FAILED","fromAccountId":"%s","toAccountId":"%s",
                 "amount":500,"currency":"USD","failureReason":"Insufficient funds","channel":"MOBILE"}
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), from, to);
        TransactionEvent event = mapper.readValue(json, TransactionEvent.class);
        assertThat(NotificationService.messagesFor(event)).singleElement()
                .satisfies(n -> assertThat(n.getMessage()).isEqualTo("Transfer of 500 USD failed: Insufficient funds"));
    }
}
