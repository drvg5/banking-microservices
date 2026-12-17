package com.bank.transaction.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;

/**
 * REST client for account-service, wrapped in the standard resilience stack.
 *
 * Execution order (Resilience4j default, outermost first):
 *   Retry -> CircuitBreaker -> Bulkhead -> HTTP call (with connect/read timeouts)
 * so every retry attempt is counted by the breaker, and an open breaker or full bulkhead
 * fails in microseconds without touching the network.
 *
 * Debit and credit are retried too. That is only safe because each call carries an
 * Idempotency-Key that account-service de-duplicates. Never retry a non-idempotent write.
 */
@Component
public class AccountClient {

    static final String ACCOUNT_SERVICE = "accountService";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final RestClient restClient;

    public AccountClient(RestClient.Builder builder,
                         @Value("${clients.account-service.url}") String baseUrl,
                         @Value("${clients.account-service.connect-timeout:1s}") Duration connectTimeout,
                         @Value("${clients.account-service.read-timeout:2s}") Duration readTimeout) {
        this.restClient = builder.baseUrl(baseUrl)
                .requestFactory(HttpClients.withTimeouts(connectTimeout, readTimeout))
                .build();
    }

    @Retry(name = ACCOUNT_SERVICE)
    @CircuitBreaker(name = ACCOUNT_SERVICE)
    @Bulkhead(name = ACCOUNT_SERVICE)
    public AccountView get(UUID accountId) {
        return restClient.get().uri("/api/accounts/{id}", accountId)
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, (req, res) -> {
                    throw new AccountOperationException("Account " + accountId + " not available", res.getStatusCode().value());
                })
                .body(AccountView.class);
    }

    @Retry(name = ACCOUNT_SERVICE)
    @CircuitBreaker(name = ACCOUNT_SERVICE)
    @Bulkhead(name = ACCOUNT_SERVICE)
    public AccountView debit(UUID accountId, BigDecimal amount, String operationId) {
        return move(accountId, "debit", amount, operationId);
    }

    @Retry(name = ACCOUNT_SERVICE)
    @CircuitBreaker(name = ACCOUNT_SERVICE)
    @Bulkhead(name = ACCOUNT_SERVICE)
    public AccountView credit(UUID accountId, BigDecimal amount, String operationId) {
        return move(accountId, "credit", amount, operationId);
    }

    private AccountView move(UUID accountId, String op, BigDecimal amount, String operationId) {
        return restClient.post().uri("/api/accounts/{id}/" + op, accountId)
                .header("Idempotency-Key", operationId)
                .body(Map.of("amount", amount))
                .retrieve()
                .onStatus(status -> status.value() == 409, (req, res) -> {
                    throw new ConcurrentUpdateException(detail(res, op + " conflicted"));
                })
                .onStatus(HttpStatusCode::is4xxClientError, (req, res) -> {
                    throw new AccountOperationException(detail(res, op + " rejected by account-service"),
                            res.getStatusCode().value());
                })
                .body(AccountView.class);
    }

    private static String detail(ClientHttpResponse res, String fallback) {
        try {
            String detail = MAPPER.readTree(res.getBody()).path("detail").asText(null);
            return detail != null ? detail : fallback;
        } catch (IOException e) {
            return fallback;
        }
    }

    public record AccountView(UUID id, String accountNumber, UUID customerId, String currency,
                              BigDecimal balance, String status) { }
}
