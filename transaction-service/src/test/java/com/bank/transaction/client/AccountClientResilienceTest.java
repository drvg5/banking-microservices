package com.bank.transaction.client;

import com.bank.transaction.domain.TransactionRepository;
import com.bank.transaction.outbox.OutboxRepository;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.ResourceAccessException;

import java.math.BigDecimal;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Proves the resilience config actually does what the YAML claims, against a fake account-service.
 * Runs the real Spring context (so the Resilience4j aspects are applied) without a database.
 */
@SpringBootTest(properties = {
        "spring.autoconfigure.exclude="
                + "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration",
        // No broker in this test: don't create topics, start listeners or run the outbox relay.
        "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false",
        "outbox.relay.enabled=false",
        "clients.account-service.read-timeout=300ms",
        "resilience4j.retry.instances.accountService.wait-duration=10ms",
        "resilience4j.circuitbreaker.instances.accountService.slow-call-duration-threshold=250ms"
})
class AccountClientResilienceTest {

    static final WireMockServer accountService = new WireMockServer(WireMockConfiguration.options().dynamicPort());

    static {
        accountService.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("clients.account-service.url", accountService::baseUrl);
    }

    @AfterAll
    static void stop() {
        accountService.stop();
    }

    @MockitoBean
    TransactionRepository transactionRepository;

    @MockitoBean
    OutboxRepository outboxRepository;

    @Autowired
    AccountClient client;

    @Autowired
    CircuitBreakerRegistry breakers;

    private final UUID accountId = UUID.randomUUID();

    @BeforeEach
    void reset() {
        accountService.resetAll();
        breakers.circuitBreaker("accountService").reset();
    }

    private String accountJson() {
        return """
                {"id":"%s","accountNumber":"0000000001","customerId":"%s","currency":"USD","balance":10,"status":"ACTIVE"}
                """.formatted(accountId, UUID.randomUUID());
    }

    @Test
    void retriesTransient5xxAndSucceeds() {
        accountService.stubFor(post(urlPathMatching("/api/accounts/.*/debit")).inScenario("flaky")
                .whenScenarioStateIs(STARTED).willReturn(aResponse().withStatus(503)).willSetStateTo("recovered"));
        accountService.stubFor(post(urlPathMatching("/api/accounts/.*/debit")).inScenario("flaky")
                .whenScenarioStateIs("recovered")
                .willReturn(okJson(accountJson())));

        assertThat(client.debit(accountId, BigDecimal.ONE, "op-1").id()).isEqualTo(accountId);

        // Both attempts carried the SAME idempotency key, which is what makes the retry safe.
        accountService.verify(2, postRequestedFor(urlPathMatching("/api/accounts/.*/debit"))
                .withHeader("Idempotency-Key", equalTo("op-1")));
    }

    @Test
    void businessRejectionIsNotRetriedAndDoesNotTripTheBreaker() {
        accountService.stubFor(post(urlPathMatching("/api/accounts/.*/debit")).willReturn(
                aResponse().withStatus(422).withHeader("Content-Type", "application/problem+json")
                        .withBody("{\"detail\":\"Insufficient funds in account 0000000001\"}")));

        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> client.debit(accountId, BigDecimal.ONE, "op-x"))
                    .isInstanceOf(AccountOperationException.class)
                    .hasMessageContaining("Insufficient funds");
        }
        accountService.verify(10, postRequestedFor(urlPathMatching("/api/accounts/.*/debit")));
        assertThat(breakers.circuitBreaker("accountService").getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void readTimeoutStopsAHangingCall() {
        accountService.stubFor(get(urlPathMatching("/api/accounts/.*"))
                .willReturn(okJson(accountJson()).withFixedDelay(2_000)));

        long start = System.nanoTime();
        assertThatThrownBy(() -> client.get(accountId)).isInstanceOf(ResourceAccessException.class);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        // 3 attempts x 300ms timeout, instead of hanging for the full 2s (or forever).
        assertThat(elapsedMs).isLessThan(1_800);
    }

    @Test
    void breakerOpensAfterRepeatedFailuresAndThenFailsFastWithoutCallingDownstream() {
        accountService.stubFor(get(urlPathMatching("/api/accounts/.*")).willReturn(aResponse().withStatus(500)));

        // Each call = up to 3 attempts, all counted by the breaker. After 5 recorded failures
        // (minimum-number-of-calls) at a 100% failure rate it opens, part-way through the 2nd call.
        assertThatThrownBy(() -> client.get(accountId)).isInstanceOf(org.springframework.web.client.HttpServerErrorException.class);
        assertThatThrownBy(() -> client.get(accountId)).isInstanceOf(CallNotPermittedException.class);
        assertThat(breakers.circuitBreaker("accountService").getState()).isEqualTo(CircuitBreaker.State.OPEN);

        int callsSoFar = accountService.getAllServeEvents().size();
        assertThatThrownBy(() -> client.get(accountId)).isInstanceOf(CallNotPermittedException.class);
        assertThat(accountService.getAllServeEvents()).hasSize(callsSoFar); // never left the JVM
    }
}
