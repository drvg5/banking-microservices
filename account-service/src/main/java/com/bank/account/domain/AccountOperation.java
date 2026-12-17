package com.bank.account.domain;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** Record of an applied debit/credit, keyed by the caller's operation id (idempotency key). */
@Entity
@Table(name = "account_operations")
public class AccountOperation {

    @Id
    @Column(name = "operation_id")
    private String operationId;

    @Column(name = "account_id", nullable = false)
    private UUID accountId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OperationType type;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected AccountOperation() { }

    public AccountOperation(String operationId, UUID accountId, OperationType type, BigDecimal amount) {
        this.operationId = operationId;
        this.accountId = accountId;
        this.type = type;
        this.amount = amount;
        this.createdAt = Instant.now();
    }

    /** Same key must mean the same request. A reused key with different content is a client bug. */
    public boolean matches(UUID accountId, OperationType type, BigDecimal amount) {
        return this.accountId.equals(accountId) && this.type == type && this.amount.compareTo(amount) == 0;
    }

    public String getOperationId() { return operationId; }
}
