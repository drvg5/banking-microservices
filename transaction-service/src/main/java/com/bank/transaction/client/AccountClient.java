package com.bank.transaction.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

/**
 * Synchronous REST client for account-service.
 * Stage 0 on purpose: no timeouts, retries or circuit breaker. If account-service
 * is slow, this thread hangs; if it is down, every transfer fails. Stage 1 fixes it.
 */
@Component
public class AccountClient {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final RestClient restClient;

    public AccountClient(RestClient.Builder builder,
                         @Value("${clients.account-service.url}") String baseUrl) {
        this.restClient = builder.baseUrl(baseUrl).build();
    }

    public AccountView get(UUID accountId) {
        return restClient.get().uri("/api/accounts/{id}", accountId)
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, (req, res) -> {
                    throw new AccountOperationException("Account " + accountId + " not available", res.getStatusCode().value());
                })
                .body(AccountView.class);
    }

    public AccountView debit(UUID accountId, BigDecimal amount) {
        return move(accountId, "debit", amount);
    }

    public AccountView credit(UUID accountId, BigDecimal amount) {
        return move(accountId, "credit", amount);
    }

    private AccountView move(UUID accountId, String op, BigDecimal amount) {
        return restClient.post().uri("/api/accounts/{id}/" + op, accountId)
                .body(Map.of("amount", amount))
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, (req, res) -> {
                    ProblemDetail problem = null;
                    try {
                        problem = MAPPER
                                .readValue(res.getBody(), ProblemDetail.class);
                    } catch (Exception ignored) { }
                    String detail = problem != null && problem.getDetail() != null
                            ? problem.getDetail() : op + " rejected by account-service";
                    throw new AccountOperationException(detail, res.getStatusCode().value());
                })
                .body(AccountView.class);
    }

    public record AccountView(UUID id, String accountNumber, UUID customerId, String currency,
                              BigDecimal balance, String status) { }
}
