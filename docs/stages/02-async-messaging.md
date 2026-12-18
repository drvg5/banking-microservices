# Stage 2: Async processing with Kafka, the transactional outbox, and idempotent consumers

**Goal:** accept a transfer even when its dependencies are down, tell other services what happened
without ever losing or inventing an event, and make sure no duplicate delivery can do anything twice.

At the end of Stage 1, a transfer was a synchronous chain: gateway → transaction-service → account-service.
Stage 1 made that chain fail *fast*, but it still failed. With account-service down, a customer got a 503 and had
to try again. Also, nothing outside transaction-service learned that money had moved.

## What changed

| Piece | What it does | Where to look |
|---|---|---|
| Async transfers | `POST /transfers` saves a `PENDING` row and answers **202 Accepted** + `Location`. A Kafka worker does the debit and credit. | `TransactionController`, `TransactionService.requestTransfer / processTransfer` |
| Transactional outbox | Event rows are written in the **same local DB transaction** as the state change | `V2__async_transfers_and_outbox.sql`, `OutboxWriter`, `TransactionStore` |
| Outbox relay | Polls unpublished rows (`FOR UPDATE SKIP LOCKED`), publishes with `acks=all`, marks them published after the broker acks | `OutboxRelay` |
| Two topics | `banking.transfers.requested` (internal work queue, keyed by **source account**) and `banking.transactions.events` (public outcomes, keyed by **transaction id**) | `Topics`, `KafkaConfig` |
| Idempotent transfer worker | Skips transfers that are already finished. Re-runs steps with the same idempotency keys. `@Version` lets only one worker record the outcome. | `TransferRequestListener`, `TransactionService.processTransfer` |
| Retry vs dead-letter | Transient errors are redelivered with exponential backoff (1s → 30s). Poison messages and exhausted retries go to `<topic>.DLT`. | `KafkaConfig.kafkaErrorHandler` |
| **notification-service** (new) | Consumes transaction events and writes per-account notifications. `processed_events` table plus `INSERT … ON CONFLICT DO NOTHING` in the same transaction. | `notification-service/` |
| Tolerant reader | Consumer has its own copy of the event contract and ignores unknown fields and statuses | `notification-service/.../TransactionEvent.java` |
| Kafka (KRaft, no ZooKeeper) | Single broker. Broker auto-create is off, so topics are declared by the services that own them. Optional kafka-ui. | `docker-compose.yml` |
| Tools | `scripts/events.sh`: tail topics, show consumer lag, replay a consumer group, read DLTs, count the outbox backlog | `scripts/events.sh` |
| Tests | Embedded-Kafka test proves retry and dead-letter routing. Unit tests cover the worker's state machine, relay ordering and consumer de-duplication. | `TransferWorkerKafkaTest`, `TransactionServiceTest`, `OutboxRelayTest`, `NotificationServiceTest` |

**API change:** `POST /api/transactions/transfers` now needs `currency` in the body and returns `202` with status
`PENDING`. Poll `GET /api/transactions/{id}` (or read the event) for the outcome. Deposits and withdrawals stay
synchronous: a cash machine needs an answer *now*, and they touch only one account.

## How a transfer flows now

```
client ──POST /transfers──▶ transaction-service
                             │  ONE local DB transaction:
                             │    INSERT transactions (PENDING)
                             │    INSERT outbox_events (TransferRequested)
◀──── 202 Accepted ──────────┘
                             OutboxRelay (every 200ms)
                               SELECT … FOR UPDATE SKIP LOCKED ─▶ Kafka: banking.transfers.requested
                                                                   (key = fromAccountId)
                             TransferRequestListener (3 consumers, one per partition)
                               processTransfer(txId):
                                 already finished? → ignore (duplicate)
                                 validate accounts + currency     ─▶ account-service (Stage 1 resilience)
                                 debit  (key txId:debit)          ─▶ account-service
                                 credit (key txId:credit)         ─▶ account-service
                                 ONE local DB transaction:
                                   UPDATE transactions (COMPLETED / FAILED / COMPENSATED…)
                                   INSERT outbox_events (TransactionCompleted …)
                             OutboxRelay ─▶ Kafka: banking.transactions.events (key = transactionId)
                                                   │
                                                   ▼
                             notification-service (group "notification-service")
                               ONE local DB transaction:
                                 INSERT processed_events (eventId) ON CONFLICT DO NOTHING → 0 rows? duplicate, stop
                                 INSERT notifications
```

## See it work

```bash
docker compose down -v                  # new database (notification_db) is created by init.sql on a fresh volume
docker compose up --build -d && ./scripts/smoke-test.sh

./scripts/events.sh topics              # the four topics (two main, two dead-letter)
./scripts/events.sh tail                # every outcome event, with key and partition
./scripts/events.sh lag                 # consumer groups and their lag

# 1. account-service outage: transfers are still accepted
./scripts/chaos.sh down
#   fire a few transfers: all 202 PENDING. ./scripts/events.sh lag shows them queued.
./scripts/chaos.sh reset                # they complete on the next redelivery

# 2. Kafka outage: transfers are STILL accepted (the API only writes to Postgres)
docker compose stop kafka
#   fire transfers, then: ./scripts/events.sh outbox   -> unpublished > 0
docker compose start kafka              # the relay drains the outbox, the worker completes them

# 3. Redeliver every event to notification-service: no duplicate notifications
./scripts/events.sh replay

# 4. Poison message: goes to the DLT after one attempt instead of blocking the partition
echo 'not-json' | docker compose exec -T kafka /opt/kafka/bin/kafka-console-producer.sh \
  --bootstrap-server localhost:9092 --topic banking.transfers.requested
./scripts/events.sh dlt

docker compose --profile tools up -d kafka-ui   # optional UI on http://localhost:8090
```

What I measured while building this stage (single laptop-class sandbox, everything in Docker):

| Scenario | Stage 1 (sync) | Stage 2 (async) |
|---|---|---|
| `POST /transfers`, healthy | final answer in the response | **12–18ms**, 202 PENDING |
| Time until the transfer is `COMPLETED` | same request | **~220ms** (mostly the relay's 200ms poll interval) |
| account-service down, 5 transfers | 5 × 503, client must retry | 5 × **202 in ~12ms**. Queued behind the first one, which retried with backoff. All 5 completed after restore, balances exact. |
| Kafka down, 3 transfers | n/a | 3 × **202 in ~13ms**. 3 rows waited in the outbox and all completed ~4s after Kafka came back. |
| Replay all 23 events to notification-service | n/a | 23 duplicates detected, **0 new notifications** (42 before, 42 after) |
| Unparseable message on the work topic | n/a | 1 attempt, then DLT. The partition keeps moving. |

## The key idea: the dual-write problem

The naive version of "save, then publish" is:

```java
@Transactional
void transfer() {
    repository.save(tx);          // 1. DB
    kafka.send("events", event);  // 2. broker
}
```

Two systems, no shared transaction, so every ordering is broken somewhere:

| Failure | Result |
|---|---|
| Kafka send fails after the DB save | The transfer exists but no one is told. **Lost event.** |
| Send succeeds, then the DB commit fails (constraint, crash, timeout) | Consumers act on a transfer that **never existed**. Phantom event. |
| Send from an `afterCommit` hook, and the process dies in between | Lost event again, just rarer, so it's harder to find |

The **transactional outbox** removes the second system from the transaction. The event is just another row,
committed atomically with the state change. Publishing becomes a separate, retryable step that reads
committed data. Either both the state change and the event exist, or neither does.

What it costs: **at-least-once** delivery (the relay can crash after the broker acks but before it marks
the row published), some latency (the poll interval), and a table to look after (cleanup job, backlog alerting).

## Design decisions and trade-offs (what interviewers probe)

**Why make transfers async at all?** Three reasons. *Availability:* accepting a transfer depends only on
transaction-service and its database, not on account-service or Kafka. *Load levelling:* a burst of transfers
becomes a queue that the worker drains at the rate account-service can take, instead of a thundering herd hitting it.
*Retries for free:* a transient failure becomes a delayed redelivery instead of a 503 the client has to handle.
The cost is that the client no longer gets the final answer in the response. It gets a resource to poll (`Location`)
or an event to subscribe to, and the UX has to show "processing". Real payment systems separate *accepting*
a payment from *settling* it in the same way.

**Why not "the API publishes straight to Kafka"?** That's the dual write above. A second option is to make Kafka the
system of record and build the DB from it (event sourcing, Stage 7). The outbox keeps the database
authoritative, and that's what most banks run.

**Polling relay vs CDC (Debezium)?** Polling is simple, has no extra infrastructure, and is easy to reason about. Its
costs are latency (the ~220ms above is mostly the 200ms poll) and DB load from polling. Change Data Capture tails the
Postgres WAL, so it has very low latency and no polling queries, but you have to run Kafka Connect + Debezium, manage
replication slots (an abandoned slot keeps WAL forever and fills the disk), and it's harder to debug. My rule of thumb:
start with polling, and move to CDC when latency or throughput requires it. The outbox table design is the same either way.

**What delivery guarantee do you have?** At-least-once from producer to consumer. **Exactly-once *effect*** comes from
idempotent consumers. Kafka's "exactly-once semantics" (idempotent producer + transactions + `read_committed`) only covers
Kafka-to-Kafka pipelines. The moment a consumer writes to Postgres or calls an API, you need idempotency anyway. Saying this
clearly is a strong senior signal.

**How do you make a consumer idempotent?** Two techniques, both used here:
1. *Natural idempotency via state:* the transfer worker skips any transaction that is already finished, and every remote
   step carries a deterministic idempotency key (`<txId>:debit`), so re-running from the top is safe.
2. *Processed-message log:* notification-service inserts the `eventId` into `processed_events` **in the same local
   transaction** as its side effect. `ON CONFLICT DO NOTHING` makes check-and-insert atomic. A `SELECT` followed by an `INSERT` has a race.
   The `eventId` is the outbox row id, so it stays the same across relay re-publishes and topic replays.
Side effects outside your DB (sending an email or SMS) can't share that transaction. You make them idempotent at the
provider (an idempotency key) or accept a rare duplicate and say so.

**Why `@Version` on Transaction if the worker is idempotent anyway?** During a consumer-group rebalance, the same message can be
handled by two consumers at once. Both run the same idempotent debit and credit, so no money moves twice, but both would
try to record `COMPLETED` and publish two outcome events with *different* event ids. Optimistic locking lets exactly one
commit. The loser gets `OptimisticLockingFailureException` and backs off.

**How do you choose the message key?** The key decides the partition, and Kafka orders messages only *within* a partition.
- Work queue: key = **source account**. Transfers out of one account run one at a time, in order. That's what you want
  for balance checks, and it also prevents optimistic-lock fights on the same row.
- Outcome events: key = **transaction id**. All events for one transaction stay in order, and load spreads evenly.
Watch out for **hot keys**: one very busy account (a payroll account) pins one partition. Partitions also cap
parallelism: with 3 partitions, a 4th consumer in the group sits idle.

**Blocking retries or retry topics?** Here, retries are *blocking*: while one message backs off, its partition waits (the
outage demo shows the other four transfers from that account queued behind the first). That preserves per-account order,
which matters for money. Non-blocking retry topics (`@RetryableTopic`: `-retry-1s`, `-retry-10s`, …) keep the main topic
moving but **give up ordering**. They suit independent messages such as notifications. Either way you need a **DLT**, so one
poison message can't stall a partition forever, plus an alert on DLT depth and a redrive tool.

**Retry multiplication again.** Each delivery attempt goes through Resilience4j (3 attempts), and Kafka redelivers
up to 7 times, so that's up to 21 calls for one message. The circuit breaker keeps this sane: once it's open, each redelivery
fails in microseconds without touching the network. Stage 1's "retry in one layer" rule bends here. Short in-process
retries absorb blips, and long Kafka backoffs absorb outages.

**Why is "breaker open" a FAILURE for deposits but a RETRY for transfers?** For a synchronous call, failing fast with
"nothing was moved" *is* the right answer, because the client is waiting and can retry. For an accepted async transfer, the
client already has a 202 and a promise. "Nothing was moved yet" just means "try again later".

**What happens when retries run out?** The message goes to `banking.transfers.requested.DLT` with the exception in its
headers, and the transaction stays `PENDING` with a reason. Nothing is guessed and nothing is compensated blindly.
A recovery process that re-drives stuck `PENDING` transfers is the heart of Stage 3 (Saga).

**Thin vs fat events?** `TransferRequested` is thin (just the id), because its consumer is the same service and reads fresh
state from its own DB. `TransactionEvent` is fat (full state), because other services must not call back or read our DB to
understand it. Fat events cost payload size and schema coupling. Thin events cost a callback, and a stale read if
you're unlucky.

**How do you evolve the event schema?** Treat events as a public API. Make additive changes only (new optional fields), include a
`schemaVersion`, and give consumers a tolerant reader (ignore unknown fields and values; see the test that sends an extra
`channel` field and the one with an unknown status). For a breaking change, publish v2 on a new topic in parallel and
migrate consumers. At scale, add a schema registry (Avro/Protobuf) with compatibility rules enforced in CI. Don't put Java
class names in message headers (Spring's default JSON type headers), or your consumers have to share your packages.

**Doesn't the relay hold DB locks while it talks to Kafka? Stage 1 said never do that.** Correct, and it's deliberate here:
it runs on one background thread, not a request thread, the batch is small, and the producer timeouts
(`max.block.ms`, `delivery.timeout.ms`) bound how long it can wait. `SKIP LOCKED` means a second relay instance takes the
*next* rows instead of waiting. One honest caveat: with several relay instances, two events for the same key could be
published out of order. The usual fixes are a single active relay (leader election, or one per partition of the
outbox) or CDC.

**Why does the relay stop at the first failure?** If event 2 fails and the relay carries on, event 3 can reach Kafka before
event 2, which breaks per-key order. Stopping keeps the order, and Kafka is probably down anyway.

**Single broker, replication factor 1. What changes in production?** 3+ brokers, `replication.factor=3`,
`min.insync.replicas=2`, producers with `acks=all` and idempotence on. An acknowledged write then survives losing a
broker. Turn off `unclean.leader.election`, and consider rack awareness. Also, consumers commit offsets *after*
processing (`ack-mode: record`, no auto-commit), so a crash means redelivery, never loss.

**Why did auto-create topics get turned off?** With auto-create on, a typo in a topic name silently creates a new topic that
nobody reads. Here each service declares the topics it owns (`NewTopic` beans), and a wrong name fails loudly.

**A real-world gotcha from building this.** Spring Kafka 3.3 changed the default dead-letter topic suffix from `.DLT`
to `-dlt`. The embedded test broker auto-created the new name, so the recoverer "worked" while the test reading `.DLT`
timed out. In Compose (auto-create off) the publish would have failed instead. The fix: name the destination
explicitly instead of relying on a library default. It's a good story about why you should pin behaviour you depend on.

## Interview sound bites

* "We never publish to Kafka from inside a business transaction. The event is a row in an outbox table, committed
  with the state change, and a relay publishes it. No lost events, no phantom events."
* "Delivery is at-least-once, so every consumer is idempotent: a processed-events table written in the same transaction as
  the side effect. That gives exactly-once *effect*. Kafka's exactly-once doesn't cover writes to your database."
* "We key transfer messages by source account. Kafka orders within a partition, so transfers from one account run in order,
  one at a time."
* "Transient failures get blocking retries with backoff, because we need per-account order. Poison messages go to a DLT
  after one attempt, so a bad message can't stall a partition."
* "Accepting a transfer depends only on our own database. We showed it accepting transfers with account-service down
  and with Kafka down. Both caught up when the dependency came back, with exact balances."
* "We replayed the whole topic into the notification service and it created zero duplicate notifications."

## Exercises

1. Add `@RetryableTopic` (non-blocking retries) to notification-service. Why is that fine there but wrong for transfers?
2. Replace the polling relay with Debezium's outbox event router. What happens to the replication slot when Connect is down
   for a day?
3. Expose `outbox_events` backlog and oldest-unpublished age as metrics. What would you alert on? (Stage 4.)
4. Write a DLT redrive tool: read `banking.transfers.requested.DLT`, show the exception header, republish on confirmation.
5. Make the worker's processing transactional with Kafka transactions (`read_committed`). What does it still *not* protect?
6. Add an `account-service` outbox that publishes `AccountDebited/AccountCredited` with the balance after the change, and
   build a read-only statement service from it. (A preview of CQRS in Stage 7.)
