package com.bank.transaction.domain;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "transactions")
public class Transaction {

    @Id
    private UUID id;

    @Column(name = "idempotency_key", nullable = false, unique = true)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransactionType type;

    @Column(name = "from_account_id")
    private UUID fromAccountId;

    @Column(name = "to_account_id")
    private UUID toAccountId;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TransactionStatus status;

    @Column(name = "failure_reason")
    private String failureReason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    /** Wrapper type on purpose: null means "new", so save() inserts without a select first. */
    @Version
    private Long version;

    protected Transaction() { }

    public Transaction(String idempotencyKey, TransactionType type, UUID fromAccountId, UUID toAccountId,
                       BigDecimal amount, String currency) {
        this.id = UUID.randomUUID();
        this.idempotencyKey = idempotencyKey;
        this.type = type;
        this.fromAccountId = fromAccountId;
        this.toAccountId = toAccountId;
        this.amount = amount;
        this.currency = currency.toUpperCase();
        this.status = TransactionStatus.PENDING;
        this.createdAt = Instant.now();
        this.updatedAt = createdAt;
    }

    public void complete() { transition(TransactionStatus.COMPLETED, null); }
    public void fail(String reason) { transition(TransactionStatus.FAILED, reason); }
    public void compensated(String reason) { transition(TransactionStatus.COMPENSATED, reason); }
    public void needsReview(String reason) { transition(TransactionStatus.NEEDS_REVIEW, reason); }

    /** Stay PENDING but record why: used when the outcome of a remote step is not yet known. */
    public void markInDoubt(String reason) {
        if (status != TransactionStatus.PENDING) {
            throw new IllegalStateException("Transaction " + id + " already " + status);
        }
        this.failureReason = reason;
        this.updatedAt = Instant.now();
    }

    private void transition(TransactionStatus next, String reason) {
        if (status != TransactionStatus.PENDING) {
            throw new IllegalStateException("Transaction " + id + " already " + status);
        }
        this.status = next;
        this.failureReason = reason;
        this.updatedAt = Instant.now();
    }

    public boolean isFinished() { return status != TransactionStatus.PENDING; }

    public UUID getId() { return id; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public TransactionType getType() { return type; }
    public UUID getFromAccountId() { return fromAccountId; }
    public UUID getToAccountId() { return toAccountId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public TransactionStatus getStatus() { return status; }
    public String getFailureReason() { return failureReason; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
