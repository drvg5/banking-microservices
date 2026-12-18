package com.bank.transaction.api;

import com.bank.transaction.domain.Transaction;
import com.bank.transaction.domain.TransactionStatus;
import com.bank.transaction.domain.TransactionType;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class TransactionDtos {
    private TransactionDtos() { }

    /** An amount without a currency is meaningless. The worker checks it matches both accounts. */
    public record TransferRequest(@NotNull UUID fromAccountId, @NotNull UUID toAccountId,
                                  @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 4) BigDecimal amount,
                                  @NotNull @Pattern(regexp = "[A-Za-z]{3}") String currency) { }

    public record SingleLegRequest(@NotNull UUID accountId,
                                   @NotNull @DecimalMin("0.01") @Digits(integer = 15, fraction = 4) BigDecimal amount) { }

    public record TransactionResponse(UUID id, TransactionType type, UUID fromAccountId, UUID toAccountId,
                                      BigDecimal amount, String currency, TransactionStatus status,
                                      String failureReason, Instant createdAt, Instant updatedAt) {
        public static TransactionResponse from(Transaction t) {
            return new TransactionResponse(t.getId(), t.getType(), t.getFromAccountId(), t.getToAccountId(),
                    t.getAmount(), t.getCurrency(), t.getStatus(), t.getFailureReason(),
                    t.getCreatedAt(), t.getUpdatedAt());
        }
    }
}
