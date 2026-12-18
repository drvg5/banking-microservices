package com.bank.notification.messaging;

import com.bank.notification.service.NotificationService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Its own consumer group, so it gets EVERY event independently of any other subscriber
 * (pub/sub across groups, work-sharing within a group).
 */
@Component
public class TransactionEventListener {

    private final NotificationService notifications;
    private final ObjectMapper mapper;

    public TransactionEventListener(NotificationService notifications, ObjectMapper mapper) {
        this.notifications = notifications;
        this.mapper = mapper;
    }

    @KafkaListener(id = "notification-consumer", topics = "banking.transactions.events",
            groupId = "notification-service", concurrency = "3")
    public void onTransactionEvent(ConsumerRecord<String, String> record) throws JsonProcessingException {
        notifications.handle(mapper.readValue(record.value(), TransactionEvent.class));
    }
}
