# Stage 0: Foundation

**Goal:** a working, deliberately simple microservice system with clean service boundaries,
so every later stage has a real problem to solve.

## What was built

| Piece | What it does | Where to look |
|---|---|---|
| Service per bounded context | customer, account, transaction each own their data and API | `*/src/main/java` |
| Database per service | 3 logical DBs; no service reads another's tables | `infra/postgres/init.sql` |
| Schema migrations | Flyway, `ddl-auto: validate` so Hibernate never mutates prod schemas | `*/db/migration` |
| Rich domain model | `Account.debit/credit` enforce invariants, not the controller | `Account.java` |
| Optimistic locking | `@Version` on `Account` → concurrent debits get a 409, not a lost update | `Account.java`, `GlobalExceptionHandler` |
| Money as `BigDecimal` / `NUMERIC(19,4)` | never `double` for money | entities + migrations |
| Idempotency keys | `Idempotency-Key` header + unique constraint; a replayed POST returns the original result | `TransactionService` |
| Compensating action | transfer = debit, then credit; if credit fails, re-credit the source | `TransactionService.transfer` |
| API gateway | single entry point; blocks internal `/debit` `/credit` from the outside | `api-gateway/application.yml` |
| Errors as RFC 7807 | `ProblemDetail` JSON for every failure | `GlobalExceptionHandler` |
| Container build | one multi-stage Dockerfile, non-root user, `MaxRAMPercentage` | `Dockerfile` |

## Try it

```bash
docker compose up --build -d
./scripts/smoke-test.sh
```

### Break it on purpose (this is the setup for Stage 1)

```bash
docker compose stop account-service
curl -XPOST localhost:8080/api/transactions/transfers -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-1' -d '{"fromAccountId":"<id>","toAccountId":"<id>","amount":1}'
```

When I ran this, the request **hung for over two minutes** without an answer. Nothing has a timeout:
the gateway waits on transaction-service, which waits on account-service. Under load, every Tomcat thread
gets stuck the same way and transaction-service goes down too, even though only account-service failed.
That is a **cascading failure**, and Stage 1 fixes it with timeouts, retries and circuit breakers.

## Design decisions and trade-offs (what interviewers probe)

**Why these three services?** They follow bounded contexts: customer (identity, KYC), account
(balances, the system of record for money), transaction (money movement and its history).
Each changes for different reasons and could be owned by a different team. A common mistake is
splitting by technical layer or by entity (one service per table), which produces chatty,
tightly coupled services.

**Database per service, but one Postgres instance?** Logical isolation is what matters for
coupling: no shared tables and no cross-service joins. Separate instances add operational isolation
(noisy neighbours, independent scaling, blast radius) and cost more. Local dev uses one instance. In
production I'd use separate instances or clusters for the money-critical services.

**Why is there no `@Transactional` around the transfer?** A local ACID transaction cannot include a
remote call. Wrapping it would hold a DB connection open during network I/O and still not roll back
account-service. So each step is persisted on its own and failure is handled explicitly.
Two-phase commit (XA) is the textbook alternative, but it's avoided in microservices because it's blocking,
needs a coordinator, and most HTTP services and brokers don't support it.

**What can still go wrong with the transfer? (The honest answer scores points.)**
1. *Crash between debit and credit.* The tx stays `PENDING` with money debited. Fix: a recovery job
   or, better, a durable saga (Stage 3) plus the outbox pattern (Stage 2).
2. *Timeouts are ambiguous.* If the debit call times out, we don't know whether it applied.
   Fix: idempotency keys on the account-service side too, so the caller can safely retry.
3. *Compensation can fail.* We mark the tx `NEEDS_REVIEW`. Real banks have reconciliation and
   operations queues for this. Never silently swallow it.
4. *Synchronous coupling.* transaction-service's availability is capped by account-service's.
   Fix: resilience patterns (Stage 1) and async messaging (Stage 2).

**Idempotency: how does it work and where are the edges?** The client sends a unique key per
logical operation. We look it up first, and a unique DB constraint protects against two
concurrent requests with the same key. Edge case to mention: two concurrent first requests both pass the
lookup, one wins the insert, and the other gets a constraint violation. It should then re-read and return
the winner's result. (A good exercise to implement.)

**Optimistic vs pessimistic locking for balances?** Optimistic (`@Version`) is cheap and suits
low-contention accounts: the loser gets a 409 and retries. Pessimistic (`SELECT ... FOR UPDATE`) suits
hot accounts, such as a merchant settlement account, where retries would thrash. Another option for hot accounts
is to stop updating a balance row at all and append to a ledger instead (Stage 7, event sourcing).

**Why a gateway?** One entry point for routing, and later for authentication (Stage 5), rate limiting (Stage 6),
and request tracing (Stage 4). It keeps cross-cutting concerns out of every service. Risk: it becomes a
bottleneck or a "god service" if business logic leaks into it. Keep it thin.

**Why Flyway with `ddl-auto: validate`?** Schema changes become versioned, reviewed, repeatable
artefacts. `validate` makes the app fail fast at startup if code and schema drift apart.
(It caught a real bug while building this stage: `CHAR(3)` vs `VARCHAR(3)`.)

## Interview sound bites

* "We split by bounded context, not by entity, and each service owns its data. No shared database."
* "Money movement across services can't use a local transaction, so we used idempotency keys plus
  explicit compensation, and later moved to an orchestrated saga with an outbox."
* "Every money-moving POST requires an idempotency key, because clients and gateways retry, and a retry must never
  double-debit."
* "Balances use optimistic locking. For hot accounts we'd switch to pessimistic locks or an append-only ledger."
* "The first version had no timeouts. A single slow dependency exhausted our thread pool. That's
  why we introduced circuit breakers." (Stage 1)

## Exercises

1. Handle the concurrent-same-idempotency-key race described above.
2. Add a `GET /api/customers/{id}/accounts` composite endpoint. Should it live in the gateway, in
   customer-service, or in a new BFF? Argue it both ways.
3. Reject account opening unless KYC is `VERIFIED`. Which service should enforce that?
