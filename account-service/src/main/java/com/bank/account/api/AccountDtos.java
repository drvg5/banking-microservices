package com.bank.account.api;

import com.bank.account.domain.Account;
import com.bank.account.domain.AccountStatus;
import com.bank.account.domain.AccountType;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class AccountDtos {
    private AccountDtos() { }

    public record OpenAccountRequest(
            @NotNull UUID customerId,
            @NotNull AccountType type,
            @NotBlank @Pattern(regexp = "[A-Za-z]{3}") String currency) { }

    public record AmountRequest(@NotNull @DecimalMin(value = "0.01") @Digits(integer = 15, fraction = 4) BigDecimal amount) { }

    public record StatusRequest(@NotNull AccountStatus status) { }

    public record AccountResponse(UUID id, String accountNumber, UUID customerId, AccountType type,
                                  String currency, BigDecimal balance, AccountStatus status, Instant createdAt) {
        public static AccountResponse from(Account a) {
            return new AccountResponse(a.getId(), a.getAccountNumber(), a.getCustomerId(), a.getType(),
                    a.getCurrency(), a.getBalance(), a.getStatus(), a.getCreatedAt());
        }
    }
}
