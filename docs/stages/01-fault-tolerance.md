# Stage 1: Fault tolerance

**Goal:** one sick dependency must not take the whole system down, and no retry can ever move
money twice.

At the end of Stage 0, stopping account-service made a transfer **hang for over two minutes**.
Under load, every Tomcat thread in transaction-service would get stuck the same way, so a failure in one
service spreads to its callers. That is a cascading failure.

## What changed

| Piece | What it does | Where to look |
|---|---|---|
| Timeouts on every outbound call | connect 1s, read 2s. The JDK default read timeout is *infinite*. | `client/HttpClients.java`, `application.yml` |
| Timeout budget | inner calls give up (≈6.6s worst case) before the gateway does (8s) | `transaction-service` + `api-gateway` yml |
| Retry with exponential backoff + jitter | 3 attempts, 200ms → 400ms, ±50% random | `resilience4j.retry` |
| Retry only what is safe | timeouts, 5xx, 409 conflicts. Never business 4xx, never against an open breaker. | `retry-exceptions` |
| Idempotent debit/credit | `Idempotency-Key` + `account_operations` table, same local transaction as the balance update | `AccountService.apply`, `V2__create_account_operations.sql` |
| Circuit breaker | opens at ≥50% failures **or** ≥50% slow calls (>1.5s) over the last 10 calls; probes again after 10s | `resilience4j.circuitbreaker` |
| Bulkhead | at most 20 concurrent calls to account-service, so it can't take all of Tomcat's ~200 threads | `resilience4j.bulkhead` |
| Failure classification in the saga | rejected / not attempted / **in doubt**, each handled differently | `TransactionService` |
| Fail closed on KYC lookups | can't reach customer-service → refuse to open the account (503), don't guess | `CustomerClient` |
| No remote call inside a DB transaction | `AccountService.open` no longer holds a pooled connection while calling customer-service | `AccountService.open` |
| 503 + `Retry-After`, 202 for in-doubt | clients learn to back off; "accepted, still settling" isn't reported as "done" | `GlobalExceptionHandler`, `TransactionController` |
| Toxiproxy | chaos proxy between transaction-service and account-service | `docker-compose.yml`, `scripts/chaos.sh` |
| Resilience tests | WireMock-backed tests that prove retry, timeout and breaker behaviour | `AccountClientResilienceTest` |

## See it work

```bash
docker compose up --build -d && ./scripts/smoke-test.sh

./scripts/chaos.sh down      # account-service unreachable
# fire a few transfers (see smoke-test.sh for the curl), then:
./scripts/chaos.sh status    # breaker OPEN
./scripts/chaos.sh reset     # wait ~10s: HALF_OPEN probes succeed -> CLOSED

./scripts/chaos.sh slow 3000 # account-service 3s slower than normal
```

What I measured while building this stage:

| Scenario | Stage 0 | Stage 1 |
|---|---|---|
| account-service down, 1st transfer | hung > 2 min | 503 in **0.7s** |
| …after the breaker opens | hung > 2 min | 503 in **~12ms**, no network call |
| account-service +3s latency, 1st transfer | waits it out | 503 in 6.4s (3 × 2s timeouts) |
| …after slow-call rate trips the breaker | waits it out | 503 in **~16ms** |
| fault removed | n/a | breaker half-opens after 10s, closes, transfers succeed |
| balances after all of the above | n/a | exact, and no stuck transactions |

## The key idea: classify the failure before you react

A remote call can end three ways, and they need different handling:

| Outcome | Example | Did it happen? | Right reaction |
|---|---|---|---|
| **Rejected** | 422 insufficient funds | No, and it's certain | fail the transfer; if an earlier step ran, compensate it |
| **Not attempted** | breaker open, bulkhead full | No, the request never left the JVM | fail fast, nothing to undo |
| **In doubt** | read timeout, 5xx after retries | *Unknown* | **don't guess.** Keep it `PENDING` and retry the *same* step with the *same* key later |

The classic bug is compensating an in-doubt step. Say the credit to the target timed out *after* it was
applied, and we reverse the debit anyway. The bank has just **created money**. `timedOutCreditIsNeverCompensatedBlindly`
in `TransactionServiceTest` pins this down.

`PENDING` transactions are picked up by a recovery process in Stage 3 (saga). Until then you can find
them with `select * from transactions where status = 'PENDING'`.

## Design decisions and trade-offs (what interviewers probe)

**Why retry at all? Isn't that what makes outages worse?** It is, if done naively. Retries absorb
blips like a dropped connection or a pod restarting. They amplify outages when every layer retries
(3 retries × 3 layers = 27× load) and when clients retry in lock-step. Mitigations here: retry in
**one** layer only (the service closest to the dependency; the gateway doesn't retry POSTs), capped
attempts, exponential backoff, **jitter**, and a circuit breaker that stops retries entirely once the
dependency is clearly down. At larger scale you add a **retry budget** (e.g. retries ≤ 10% of
requests).

**Why is retrying a debit safe?** Only because of idempotency keys. transaction-service derives a
deterministic key per step (`<txId>:debit`, `<txId>:credit`, `<txId>:reverse-debit`), and
account-service stores it **in the same local transaction** as the balance change. So "applied" and
"recorded" can't disagree. A retry with the same key returns the original result. If two copies race (the
original is still running when the retry arrives), the primary key lets one insert win and the loser
returns the winner's result. The same key with a different amount is rejected as a client bug.

**How did you pick the timeout values?** Start from the dependency's latency distribution: the read
timeout sits well above its p99.9 but far below "a user gives up". Then budget the chain. Each layer's
total (attempts × timeout + backoff) must be *smaller* than its caller's timeout, so the innermost
layer fails first with a meaningful error. In production you'd also propagate a **deadline** header
so a downstream service doesn't keep working on a request whose caller already gave up (gRPC does this natively).

**How did you tune the circuit breaker?** Sliding window of 10 calls, minimum 5 so a single error at low
traffic doesn't trip it, 50% failure **or** 50% slow-call threshold, 10s open, 3 half-open probes. Two
points people miss:
1. **Slow is the new down.** A dependency that answers in 10s is worse than one that's dead, because it holds
   your threads. The slow-call threshold trips on latency alone (see the `slow 3000` demo).
2. **Business errors must not trip it.** "Insufficient funds" is a healthy answer. `ignore-exceptions` keeps 4xx
   out of the failure rate. Otherwise one customer with an empty account could open the breaker
   for everyone.

**Time-based or count-based window?** Count-based is predictable at low and steady traffic. Time-based
(e.g. the last 60s) suits spiky traffic, because at high volume a count window covers too short a period to be meaningful.

**Bulkhead: semaphore or thread pool?** Semaphore bulkheads cap concurrency on the caller's thread.
They're cheap and fit blocking servlet code. Thread-pool bulkheads isolate work onto a separate pool, which also
gives you a hard timeout, but they cost a context switch and complicate thread-locals like MDC and security context.
With Java 21 virtual threads, the thread pool is no longer the scarce resource. The bulkhead becomes about
protecting the *downstream* (and your DB connection pool), not your threads.

**Fallbacks: what should happen when the breaker is open?** It's a business decision:
* *Fail closed* for money and compliance. We can't verify the customer, so we don't open the account.
* *Fail open / degrade* for reads. Show a cached balance with an "as of" timestamp, hide a
  recommendations widget, or queue the request (Stage 2 turns transfers into queued work).
Returning a fake default for a money operation is the worst option.

**Why is the breaker kept out of the health check?** If an open breaker marks this service DOWN, then
on Kubernetes the liveness probe restarts *healthy* pods because a *dependency* is sick, and readiness pulls
every replica out of the load balancer at once. Health should report *this* service's ability to work.
Dependency state belongs in metrics and alerts (Stage 4). Hence `management.health.circuitbreakers.enabled: false`.

**Gateway or service: where does resilience live?** Both, with different jobs. The gateway enforces
edge timeouts and, later, rate limits (Stage 6). Retries and breakers live next to the dependency they protect,
because only that service knows which calls are idempotent. A service mesh (Istio, Linkerd) can do
timeouts, retries and outlier ejection at the network layer without code. The trade-off is that the mesh knows nothing about
your idempotency rules.

**A subtle one: the Resilience4j version clash.** Spring Cloud's BOM pins older Resilience4j modules.
Without importing `resilience4j-bom` first, the app mixed 2.4.0 and 2.2.0 jars and failed at startup.
That's worth mentioning as a real-world "dependency management in a platform team" story.

## Interview sound bites

* "Our first version had no timeouts. One slow dependency held every request thread and took the
  caller down with it. We fixed it with timeouts, a breaker and a bulkhead, and measured it: from a two-minute hang to a
  12-millisecond 503."
* "We only retry idempotent operations. Every money-moving call carries a deterministic idempotency
  key that the receiver stores in the same transaction as the balance change."
* "We classify every failure as rejected, not attempted, or in doubt. We never compensate an in-doubt
  step, because if it actually landed, reversing the other leg creates money."
* "Our breakers trip on slow calls, not just errors. Slow is the new down."
* "Business errors don't count toward the breaker, and breaker state isn't in our liveness probe."
* "We fail closed on compliance checks and degrade gracefully on reads."

## Exercises

1. Add a `TimeLimiter`. Why does it need an async return type (`CompletableFuture`), and what does it
   give you that a read timeout doesn't?
2. Add a cached fallback for `GET /api/accounts/{id}` when the breaker is open, with an `asOf` field.
   What's the risk of serving a stale balance?
3. Make the gateway retry idempotent GETs only. Why must it never retry POST `/transfers`?
4. Replace the count-based window with a time-based one, and run `slow 1500` under load with `hey` or k6.
5. Write a recovery job that re-drives `PENDING` transfers with the same operation ids. (This is the
   heart of Stage 3, so try it first.)
