package com.bank.account.client;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.UUID;

/**
 * Call to customer-service, protected by timeouts, retry and a circuit breaker.
 *
 * Fallback policy is FAIL CLOSED: if we cannot confirm the customer exists, we refuse to open the
 * account (503) rather than guess. For a read like "show the customer's name" you might fail open
 * with a cached or partial answer instead. Which one is right is a business decision, not a technical one.
 */
@Component
public class CustomerClient {

    private final RestClient restClient;

    public CustomerClient(RestClient.Builder builder,
                          @Value("${clients.customer-service.url}") String baseUrl,
                          @Value("${clients.customer-service.connect-timeout:1s}") Duration connectTimeout,
                          @Value("${clients.customer-service.read-timeout:2s}") Duration readTimeout) {
        this.restClient = builder.baseUrl(baseUrl)
                .requestFactory(HttpClients.withTimeouts(connectTimeout, readTimeout))
                .build();
    }

    @Retry(name = "customerService")
    @CircuitBreaker(name = "customerService", fallbackMethod = "customerUnavailable")
    public CustomerSummary getCustomer(UUID customerId) {
        return restClient.get()
                .uri("/api/customers/{id}", customerId)
                .retrieve()
                .onStatus(status -> status.value() == 404, (req, res) -> {
                    throw new CustomerNotFoundException(customerId);
                })
                .body(CustomerSummary.class);
    }

    /**
     * Fallbacks are matched by exception type, most specific first. A 404 is a real answer
     * ("no such customer"), so it is rethrown untouched, not turned into "service unavailable".
     */
    @SuppressWarnings("unused")
    private CustomerSummary customerUnavailable(UUID customerId, CustomerNotFoundException notFound) {
        throw notFound;
    }

    @SuppressWarnings("unused")
    private CustomerSummary customerUnavailable(UUID customerId, Throwable cause) {
        throw new CustomerServiceUnavailableException(
                "customer-service unavailable, cannot verify customer " + customerId, cause);
    }

    public record CustomerSummary(UUID id, String firstName, String lastName, String kycStatus) { }

    public static class CustomerNotFoundException extends RuntimeException {
        public CustomerNotFoundException(UUID id) { super("Customer " + id + " not found"); }
    }
}
