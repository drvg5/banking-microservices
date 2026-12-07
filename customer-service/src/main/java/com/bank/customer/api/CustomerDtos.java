package com.bank.customer.api;

import com.bank.customer.domain.Customer;
import com.bank.customer.domain.KycStatus;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.UUID;

public final class CustomerDtos {
    private CustomerDtos() { }

    public record CreateCustomerRequest(
            @NotBlank String firstName,
            @NotBlank String lastName,
            @NotBlank @Email String email,
            String phone) { }

    public record UpdateKycRequest(@NotNull KycStatus status) { }

    public record CustomerResponse(UUID id, String firstName, String lastName, String email,
                                   String phone, KycStatus kycStatus, Instant createdAt) {
        public static CustomerResponse from(Customer c) {
            return new CustomerResponse(c.getId(), c.getFirstName(), c.getLastName(), c.getEmail(),
                    c.getPhone(), c.getKycStatus(), c.getCreatedAt());
        }
    }
}
