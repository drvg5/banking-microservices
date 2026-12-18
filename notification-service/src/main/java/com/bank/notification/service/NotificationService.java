package com.bank.notification.service;

import com.bank.notification.domain.Notification;
import com.bank.notification.domain.NotificationRepository;
import com.bank.notification.domain.ProcessedEventRepository;
import com.bank.notification.messaging.TransactionEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Turns transaction outcomes into customer notifications.
 *
 * Idempotent consumer: Kafka and the outbox relay both deliver at-least-once, so the same event
 * WILL arrive twice sometimes (relay crash after publish, consumer crash before offset commit,
 * rebalance, or an operator replaying the topic). Recording the eventId and doing the work in the
 * same local transaction turns at-least-once delivery into exactly-once EFFECT.
 */
@Service
public class NotificationService {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    private final NotificationRepository notifications;
    private final ProcessedEventRepository processed;

    public NotificationService(NotificationRepository notifications, ProcessedEventRepository processed) {
        this.notifications = notifications;
        this.processed = processed;
    }

    @Transactional
    public void handle(TransactionEvent event) {
        if (processed.markProcessed(event.eventId(), event.eventType()) == 0) {
            log.info("Duplicate event {} ({}) ignored", event.eventId(), event.eventType());
            return;
        }
        List<Notification> created = messagesFor(event);
        notifications.saveAll(created);
        log.info("Event {} ({}) -> {} notification(s)", event.eventId(), event.eventType(), created.size());
    }

    @Transactional(readOnly = true)
    public List<Notification> forAccount(UUID accountId) {
        return notifications.findByAccountIdOrderByCreatedAtDesc(accountId);
    }

    static List<Notification> messagesFor(TransactionEvent e) {
        String money = amount(e.amount()) + " " + e.currency();
        List<Notification> out = new ArrayList<>();
        switch (e.type() + ":" + e.status()) {
            case "DEPOSIT:COMPLETED" -> out.add(note(e, e.toAccountId(), "Deposit of " + money + " received"));
            case "WITHDRAWAL:COMPLETED" -> out.add(note(e, e.fromAccountId(), "Withdrawal of " + money + " completed"));
            case "TRANSFER:COMPLETED" -> {
                out.add(note(e, e.fromAccountId(), "You sent " + money + " to account " + e.toAccountId()));
                out.add(note(e, e.toAccountId(), "You received " + money + " from account " + e.fromAccountId()));
            }
            case "TRANSFER:COMPENSATED" -> out.add(note(e, e.fromAccountId(),
                    "Transfer of " + money + " could not be delivered and was refunded"));
            case "TRANSFER:NEEDS_REVIEW" -> out.add(note(e, e.fromAccountId(),
                    "Transfer of " + money + " is under review. We'll contact you."));
            default -> {
                if ("FAILED".equals(e.status())) {
                    UUID account = e.fromAccountId() != null ? e.fromAccountId() : e.toAccountId();
                    out.add(note(e, account, capitalize(e.type()) + " of " + money + " failed: " + e.failureReason()));
                }
                // Unknown type/status: a newer producer. Ignore it rather than fail (tolerant reader).
            }
        }
        return out;
    }

    private static Notification note(TransactionEvent e, UUID accountId, String message) {
        String trimmed = message.length() > 500 ? message.substring(0, 500) : message;
        return new Notification(accountId, e.transactionId(), e.eventId(), trimmed);
    }

    private static String amount(BigDecimal value) {
        return value == null ? "?" : value.stripTrailingZeros().toPlainString();
    }

    private static String capitalize(String s) {
        return s == null || s.isEmpty() ? "Transaction" : s.charAt(0) + s.substring(1).toLowerCase();
    }
}
