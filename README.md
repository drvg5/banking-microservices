# Banking Microservices: a learning platform

A small but realistic banking backend, built **one architectural concept at a time**.
Each stage is frozen as a `stage-N` branch (check it out to see the code at that point), plus a write-up in [`docs/stages/`](docs/stages) that explains the
concept, the trade-offs, and how to talk about it in a senior / lead / architect interview.

**Stack:** Java 21 · Spring Boot 3.5 · Spring Cloud 2025.0 (Gateway) · PostgreSQL 16 · Flyway · Docker Compose

## Architecture

```
                 ┌──────────────────┐
  client ──────▶ │   api-gateway    │ :8080   routes /api/**, blocks internal endpoints
                 └───┬──────┬───────┘
                     │      │      │
        ┌────────────┘      │      └─────────────┐
        ▼                   ▼                    ▼
┌───────────────┐   ┌───────────────┐   ┌────────────────────┐
│customer-service│◀──│account-service│◀──│transaction-service │
│     :8081      │   │     :8082     │   │       :8083        │
└───────┬───────┘   └───────┬───────┘   └─────────┬──────────┘
        ▼                   ▼                     ▼
   customer_db          account_db          transaction_db      (one Postgres, one DB per service)
```

From Stage 1, transaction-service reaches account-service through **Toxiproxy** (`:8474` API), so you can
inject latency and outages with `./scripts/chaos.sh`. Calls between services use timeouts, retry, a circuit breaker
and a bulkhead (Resilience4j).

* **customer-service**: customer profile and KYC status.
* **account-service**: accounts and balances. Owns the money invariants (no overdraft, active-only, optimistic locking).
* **transaction-service**: deposits, withdrawals and transfers. Orchestrates account-service with synchronous REST,
  idempotency keys and a compensating action when a transfer half-fails.
* **api-gateway**: single entry point (Spring Cloud Gateway).

## Run it

```bash
docker compose up --build -d        # first build downloads dependencies, give it a few minutes
./scripts/smoke-test.sh             # end-to-end checks through the gateway (needs curl + jq)
./scripts/chaos.sh down|slow|reset|status   # Stage 1: break things and watch the circuit breaker
docker compose down -v              # stop and wipe data
```

Swagger UI per service: http://localhost:8081/swagger-ui.html, :8082, :8083.
Circuit breaker state: http://localhost:8083/actuator/circuitbreakers.
Unit tests: `mvn test`.

## API cheat sheet (via gateway on :8080)

| Method | Path | Notes |
|---|---|---|
| POST | `/api/customers` | `{firstName, lastName, email, phone?}` |
| GET | `/api/customers/{id}` | |
| PATCH | `/api/customers/{id}/kyc` | `{status: PENDING\|VERIFIED\|REJECTED}` |
| POST | `/api/accounts` | `{customerId, type: CHECKING\|SAVINGS, currency}` (validates customer exists) |
| GET | `/api/accounts/{id}` / `?customerId=` | |
| PATCH | `/api/accounts/{id}/status` | `{status: ACTIVE\|FROZEN\|CLOSED}` |
| POST | `/api/transactions/deposits` | header `Idempotency-Key`, `{accountId, amount}` |
| POST | `/api/transactions/withdrawals` | header `Idempotency-Key`, `{accountId, amount}` |
| POST | `/api/transactions/transfers` | header `Idempotency-Key`, `{fromAccountId, toAccountId, amount}` |
| GET | `/api/transactions/{id}` / `?accountId=` | |

## Roadmap

| Stage | Concept | Status |
|---|---|---|
| 0 | [Foundation: service boundaries, DB per service, gateway, idempotency](docs/stages/00-foundation.md) | ✅ |
| 1 | [Fault tolerance: timeouts, retry, circuit breaker, bulkhead, idempotent retries](docs/stages/01-fault-tolerance.md) | ✅ |
| 2 | Async processing: Kafka events, transactional outbox, idempotent consumers | ⏳ |
| 3 | Distributed transactions: Saga (orchestration vs choreography), compensation | ⏳ |
| 4 | Observability: Micrometer, Prometheus, Grafana, OpenTelemetry tracing, correlation IDs | ⏳ |
| 5 | Security: OAuth2 / JWT with Keycloak, gateway as resource server | ⏳ |
| 6 | Scaling: multiple instances, service discovery, load balancing, Redis cache, rate limiting | ⏳ |
| 7 | Design patterns: CQRS, strategy/factory for fees, event-sourced ledger | ⏳ |
| 8 | Testing: Testcontainers, consumer-driven contracts, k6 load tests | ⏳ |
| 9 | Platform: Kubernetes + Helm, HPA, GitHub Actions CI/CD, cloud deploy | ⏳ |
