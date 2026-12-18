package com.bank.notification.api;

import com.bank.notification.domain.Notification;
import com.bank.notification.service.NotificationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/notifications")
public class NotificationController {

    private final NotificationService service;

    public NotificationController(NotificationService service) {
        this.service = service;
    }

    @GetMapping
    public List<NotificationResponse> forAccount(@RequestParam UUID accountId) {
        return service.forAccount(accountId).stream().map(NotificationResponse::from).toList();
    }

    public record NotificationResponse(UUID id, UUID accountId, UUID transactionId, String message, Instant createdAt) {
        static NotificationResponse from(Notification n) {
            return new NotificationResponse(n.getId(), n.getAccountId(), n.getTransactionId(), n.getMessage(),
                    n.getCreatedAt());
        }
    }
}
