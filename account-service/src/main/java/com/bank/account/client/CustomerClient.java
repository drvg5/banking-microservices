package com.bank.account.client;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.UUID;

/**
 * Synchronous call to customer-service. Deliberately naive in Stage 0:
 * no timeout tuning, no retry, no circuit breaker. Stage 1 fixes that.
 */
@Component
public class CustomerClient {

    private final RestClient restClient;

    public CustomerClient(RestClient.Builder builder,
                          @Value("${clients.customer-service.url}") String baseUrl) {
        this.restClient = builder.baseUrl(baseUrl).build();
    }

    public CustomerSummary getCustomer(UUID customerId) {
        return restClient.get()
                .uri("/api/customers/{id}", customerId)
                .retrieve()
                .onStatus(status -> status.value() == 404, (req, res) -> {
                    throw new CustomerNotFoundException(customerId);
                })
                .body(CustomerSummary.class);
    }

    public record CustomerSummary(UUID id, String firstName, String lastName, String kycStatus) { }

    public static class CustomerNotFoundException extends RuntimeException {
        public CustomerNotFoundException(UUID id) { super("Customer " + id + " not found"); }
    }
}
