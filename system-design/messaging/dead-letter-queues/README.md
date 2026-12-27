# Dead-letter queues in production (Node.js)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nodejs--system-design-messaging-dead-letter-queues.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nodejs.yml)

Author: Animesh Kumar Dubey

An online shop puts every order event (`OrderCreated`, `OrderPaid`,
`OrderShipped`) on a partitioned queue, and an order processor calls the
fulfilment service for each one. Most messages succeed. Some never will:
a producer build sends `qty` instead of `quantity`, or new code throws a
`TypeError` on one shape of order. Some fail for a while: a warehouse
answers 503 for ten minutes, or a call times out. Some fail for a business
reason: an item is out of stock, and retrying will not put it back on the
shelf. A pipeline that treats all of these the same way either retries a
poison message forever (and blocks every order behind it), or throws good
orders away during an outage, or ships an order twice when somebody
replays the dead letters. A **dead-letter queue (DLQ)** is where a message
goes when the pipeline gives up on it, and the design around it decides
whether the system survives production: which failures go there, how
long a message waits before it does, what is recorded about it, how per
key order is kept while it is away, and how it comes back without
overloading the service that failed in the first place.

The basic version is in [designpatterns/nodejs/microservices/deadletterqueue](../../../designpatterns/nodejs/microservices/deadletterqueue/); this lesson is the production-scale version.
That version moves a message to a dead-letter list after a few failed
attempts. This one builds the whole order-processing pipeline around it
and measures it:

* **failure classification**: poison (bad schema, will never succeed) to
  the DLQ at once; transient (503, timeout) through retry tiers; semantic
  (business rule) to an `orders.rejected` topic, never retried; unknown
  (a bug in our code) to the DLQ at once;
* **max receive count and visibility timeout** on an SQS-style queue, with
  the bug where a timeout shorter than the work dead-letters good
  messages, and the heartbeat that fixes it;
* **in-place retry against retry topics** with tiered delays (5 s, 1 min,
  10 min): head-of-line blocking on an ordered partition, the per-key
  ordering cost of moving a message out, and the **parking lot** that keeps
  later events of the same key in order (kept outside the consumer that owns
  the partition, so a crash of that consumer does not lose them);
* **exponential backoff with jitter** (none, full, equal, decorrelated)
  after an outage, measured;
* a **DLQ envelope** with the original payload and headers, error class,
  stack hash, attempt history, first and last failure time, and source
  partition and offset;
* **redrive tooling**: inspect, group by fingerprint, filter by error class,
  dry run, fix-and-replay, a **replay rate limit** so the redrive does not
  overload the downstream, and **dedupe by idempotency key**;
* **DLQ storm detection**: a bad deploy sends 40% of messages to the DLQ; an
  alert on the DLQ rate against a baseline, and a **storm breaker** that
  pauses the consumer so the messages wait in the log instead;
* DLQ **retention and size limits**, a **partitioned DLQ** and redrive
  workers that rebalance;
* a deterministic **virtual-clock load test** (downstream outage, poison
  burst, warehouse outage, six designs side by side), a short real HTTP
  run, and a capacity plan at 1x, 10x and 100x.

Everything is Node.js 22 with **zero dependencies** (`node:http`,
`node:test`). Related lessons: how to wait between attempts is
[patterns/retry-backoff](../../patterns/retry-backoff/); the breaker used
for the downstream and the storm is
[patterns/circuit-breaker](../../patterns/circuit-breaker/); dead-lettering
in a broker with exchanges is [rabbitmq-routing](../rabbitmq-routing/);
partitions, keys and rebalancing are
[kafka-partitions-consumer-groups](../kafka-partitions-consumer-groups/);
deduplication on the consumer side is
[patterns/idempotency-keys](../../patterns/idempotency-keys/).

## When to use it, and when not to

Use this design when:

* messages are processed asynchronously and some of them can fail for
  reasons the consumer cannot fix (bad data, a bug), so "retry until it
  works" would never end;
* the consumer must keep moving: one bad message must not stop the
  partition, and one failing warehouse must not make every other warehouse
  wait for its retries;
* someone must be able to see what failed, why, and replay it after a fix,
  without writing a one-off script at 3 a.m.;
* per-key order matters (an order's `OrderPaid` must not be applied before
  its `OrderCreated`), so moving a message out of the way has to be done
  with care.

Do not use it (or use less of it) when:

* the work is synchronous: the caller is waiting, so return the error and
  let the caller decide;
* losing a message is fine (metrics samples, cache warm-ups): log and drop;
* every failure is transient and the downstream recovers in seconds: plain
  in-place retry with backoff and a cap is simpler and keeps order for free;
* you cannot make the consumer idempotent: a replay will then apply some
  effects twice, and the DLQ turns a visible failure into a silent
  duplicate. Fix idempotency first.

### Requirements

Functional:

* accept order events on a partitioned topic, keyed by order id, and apply
  them to the fulfilment service in per-key order;
* classify every failure (poison, transient, semantic, unknown) and route
  each kind differently;
* retry transient failures in three tiers (5 s, 1 min, 10 min) without
  holding the partition for the delay, then dead-letter them;
* keep per-key order while a message is away: later events of that key
  wait in a parking lot that survives a consumer crash;
* write a DLQ envelope with everything needed to understand and replay the
  message; group entries by fingerprint (kind, class, stack hash);
* redrive: filter, dry run, apply a named fix, replay at a bounded rate,
  skip what was already replayed (idempotency key);
* detect a DLQ storm and pause consumption; expose `GET /health` and
  `GET /metrics` (DLQ depth, oldest message age, redrive rate).

Non-functional (the numbers the tests and the simulation check):

* healthy p50 end-to-end latency under 20 ms with retry topics while one
  partition's key is failing (measured: 10.4 ms; in place: 69.6 s);
* zero events applied out of order per key, and zero lost on a consumer
  crash (measured: 0 and 0 with the parking lot outside the consumer);
* a poison burst of 200 orders costs no retries: each poison message goes to
  the DLQ on its first attempt;
* a redrive of 2,000 entries does not push live p99 above 1 s (measured at
  50 replays/s: 32.5 ms; unlimited: 5.0 s and 1,334 entries back in the DLQ);
* a 40% bad deploy is detected within 1 s (measured: 0.2 s) and the storm
  breaker keeps the DLQ under 5% of what an alert alone lets in (194 against
  6,350 entries);
* a replay never applies an effect twice (dedupe by idempotency key in the
  redrive and in the downstream).

## Architecture

![Dead-letter pipeline: producers write order events to the orders topic (8 partitions, keyed by order id); the order processor validates, calls fulfilment and classifies failures; transient failures go through orders.retry.5s, orders.retry.1m and orders.retry.10m; poison and unknown failures go to the partitioned orders.dlq with a full envelope; semantic failures go to orders.rejected; later events of a held key wait in the parking lot; the redrive job reads the DLQ, applies a fix and replays at a bounded rate into orders.redrive; the storm alert and storm breaker watch the DLQ rate and pause the processor; the HTTP API publishes orders, starts redrives, inspects the DLQ and pauses the processor, and /metrics feeds the alarms](docs/architecture.png)

*Images generated by [`../../tools/render_diagrams.py`](../../tools/render_diagrams.py) from [`messaging_dead_letter_queues.py`](../../tools/diagrams/messaging_dead_letter_queues.py) (SVG versions: [architecture](docs/architecture.svg), [algorithms](docs/algorithms.svg), [scaling](docs/scaling.svg)). Every number in them is read from the golden files.*

```mermaid
flowchart LR
  P[Producers / POST /orders] --> O[(orders<br/>8 partitions)]
  O --> W[Order processor<br/>validate, call, classify]
  W -- ok --> F[Fulfilment service]
  W -- semantic --> R[(orders.rejected)]
  W -- transient --> T1[(orders.retry.5s)]
  T1 --> W
  T1 -. still failing .-> T2[(orders.retry.1m)]
  T2 -. still failing .-> T3[(orders.retry.10m)]
  T2 --> W
  T3 --> W
  T3 -. exhausted .-> D[(orders.dlq<br/>partitioned)]
  W -- poison / unknown --> D
  W -- later events of a held key --> K[(Parking lot<br/>+ hold table)]
  K -- head succeeded --> W
  D --> X[Redrive job<br/>filter, fix, rate limit, dedupe]
  X --> RD[(orders.redrive)]
  RD --> W
  W --> M[Storm alert + storm breaker<br/>downstream breaker]
  M -. pause .-> W
  A[Admin API, /health, /metrics] --- D
  A --- X
```

The pieces, all in `src/`:

| file | what it is |
|---|---|
| `broker.js` | an in-memory partitioned log: topics, key hashing, offsets, consumer groups with round-robin assignment, generations that fence a zombie's commits, lag |
| `consumer.js` | one worker per partition: one record at a time, a `not-before` header for the tiers, commit after handling, crash without commit |
| `errors.js` | the error classes, `classify()` and `stackHash()` |
| `messages.js` | the order event schema and the named fixes a redrive may apply |
| `pipeline.js` | the processor: the two strategies (`in-place`, `retry-topics`), tiers, hold table and parking lot, rejected topic, DLQ, breakers |
| `dlq.js` | the DLQ: envelopes, partitions, size limit with eviction, retention, summary by fingerprint, reopen on a failed replay |
| `redrive.js` | redrive jobs: a consumer group over the DLQ, filter, fix, dry run, token bucket, dedupe, progress |
| `breaker.js` | `RateMonitor` (bad ratio against a baseline) and `Breaker` (closed, open, half open with probes) |
| `backoff.js` | exponential backoff with none, full, equal and decorrelated jitter |
| `visibility.js` | an SQS-style queue with visibility timeout, max receive count and heartbeat |
| `downstream.js` | a fake fulfilment service: latency, capacity, outages, idempotency |
| `simulation.js`, `capacity.js` | the virtual-clock load test and the capacity plan |
| `http.js`, `index.js`, `observability.js`, `metrics.js`, `log.js`, `clock.js` | the HTTP API, wiring, Prometheus metrics, JSON logs, real and virtual clocks |

## How it works

![How it works: 1. seven orders classified and routed (done, DLQ poison, retry tiers then done, timeout then done, rejected, DLQ unknown, DLQ after all tiers); 2. head-of-line blocking and per-key order: in place the other orders wait 19 s; retry topics without a parking lot end order A as CREATED; with a parking lot SHIPPED; a parking lot in the consumer's memory loses 2 events on a crash, one outside the consumer loses none; 3. backoff after an outage: no jitter peaks at 1,000 calls per 100 ms, full jitter at 24; 4. redrive of 2,000 fixed entries: unlimited sends 7,556 calls into 503 and 1,334 entries back to the DLQ, 200/s and 50/s replay all 2,000](docs/algorithms.png)

### Classify, then route

Every failure is turned into one of four kinds by `classify()` in
`src/errors.js`:

| kind | examples | where it goes | why |
|---|---|---|---|
| poison | `SchemaError` (missing field, wrong type) | `orders.dlq` on the first attempt | the same bytes will fail the same way every time |
| transient | `DownstreamUnavailableError` (503), `TimeoutError` | `orders.retry.5s`, then `.1m`, then `.10m`, then `orders.dlq` | the downstream will probably recover |
| semantic | `BusinessError` (`OUT_OF_STOCK`) | `orders.rejected` | it is an answer, not a failure; a retry gives the same answer |
| unknown | `TypeError`, anything else | `orders.dlq` on the first attempt | a bug in our code does not fix itself; retrying it only hides a bad deploy |

Each DLQ entry gets a **stack hash**: a short hash of the error class, the
message with numbers, ids and quoted values replaced by placeholders, and
the top two stack frames. A schema error counts each kind of problem once,
so an order with five bad items has the same hash as an order with one. The
same bug on 2,000 different orders has one hash, so the DLQ summary shows
one line with a count, and one redrive replays them all.

### In place against retry topics

With **in-place retry** the worker retries the failing record where it
stands (backoff with jitter, a few attempts) and only then moves on. Order
is kept for free, but the partition is blocked while the head retries:
every other order in that partition waits for one warehouse. This is
head-of-line blocking.

With **retry topics** the worker publishes the failing record to
`orders.retry.5s` with a `not-before` header and moves on. The
tier consumer waits until `not-before`, tries again, and on failure
publishes to the next tier. After the last tier the record goes to the
DLQ. The partition waits for one attempt, never for a retry delay.

That one attempt is also the limit of the design. A warehouse that answers
503 in 1 ms costs the partition 1 ms per message. A warehouse that hangs
costs it the whole timeout per message: ten events for it hold every order
behind them for 10 s with a timeout of 1 s (the server uses 0.5 s). Keep the
timeout close to the normal latency of the call, and at scale give each
warehouse its own breaker, or handle several keys of a partition at the same
time.

Moving a record out breaks per-key order: the next event of the same order
(`OrderPaid`) is now ahead of the `OrderCreated` that is waiting in a tier.
The fix is a **hold table** and a **parking lot**. When a record leaves for
a tier or the DLQ, its key is marked held. Later records of a held key go to
the parking lot instead of being applied. Both must survive a crash of the
consumer that owns the partition. In this lesson they are one `Map` kept
outside the consumers, next to the in-memory broker (`durableHolds: false`
plays the version in the consumer's own memory, which a crash wipes). In
production use a database table for both, or two topics: a compacted one for
the hold table, and an ordinary one for the parked events, because compaction
keeps only the last record of each key. When the head succeeds (from a tier
or from a redrive) the key is released and its parked records are applied in
order. If the head is dead-lettered the key stays held (`onDeadLetter:
'hold'`, strict order) until a redrive or a discard; `'release'` lets the
parked records go on, trading order for availability.

### Visibility timeout and max receive count

Queues such as SQS do not have partitions to block. A received message is
hidden for the **visibility timeout**; if the consumer does not delete it
in time it becomes visible again and is received again. After
**max receive count** receives it is moved to the DLQ. `src/visibility.js`
shows the classic bug: a message whose work takes 45 s against a 30 s timeout
is received three times (the max receive count), applied three times, and dead-lettered
although nothing is wrong with it. A **heartbeat** that extends the timeout while
the work runs fixes it. For poison, the wait before each retry is the
visibility timeout itself, so a poison message takes 150 s to reach the
DLQ unless the consumer gives it up at once.

### Backoff and jitter

The tiers are the long delays. Each has one fixed delay and no jitter, on
purpose: a tier is a log read in order, and with one delay the record at its
head is always the next one due. For in-place retry, and for any client that
waits by itself, `src/backoff.js` computes `min(cap, base * 2^(attempt - 1))`
(attempt 1 is the first retry) and then:

* **full jitter**: a random value between 0 and that;
* **equal jitter**: half of it plus a random half;
* **decorrelated jitter**: a random value between `base` and three times
  the previous delay, capped.

Without jitter every client that failed at the same moment retries at the
same moment, every time.

### The DLQ envelope

```json
{
  "dlqId": "dlq-000001",
  "messageId": "msg-00018o",
  "idempotencyKey": "msg-00018o",
  "key": "ord-k4",
  "source": { "topic": "orders", "partition": 2, "offset": 192 },
  "payload": { "orderId": "ord-k4", "type": "OrderCreated", "seq": 1, "warehouse": "w-4", "items": [{ "sku": "sku-1", "qty": 2 }] },
  "headers": { "message-id": "msg-00018o", "idempotency-key": "msg-00018o", "x-request-id": "req-18o", "published-at": 5000, "schema": "order-event/v2", "producer": "order-service v1.8 (bad build)" },
  "error": { "kind": "poison", "class": "SchemaError", "message": "schema: items[0].quantity: required integer 1 to 1000", "stackHash": "e160a141" },
  "attempts": [{ "at": 5000.06, "where": "orders", "class": "SchemaError", "message": "schema: items[0].quantity: required integer 1 to 1000" }],
  "firstFailureAt": 5000.06, "lastFailureAt": 5000.06, "deadLetteredAt": 5000.06,
  "consumer": { "name": "order-processor", "version": "v1" },
  "status": "open", "redrives": 0,
  "dlq": { "partition": 2, "offset": 0 }
}
```

(From `tests/regression/golden/redrive.json`, times rounded here.) The
original payload and headers are kept unchanged, also when a fixed replay
fails again, so a replay is the same message and a fix can always start from
what the producer sent; the source partition and offset say exactly where it
came from; the producer header names the bad build; the attempt history says
where it failed each time; the request id ties it to the log line of the
request that produced it. The times here count from the start of the virtual
clock; on the server they are milliseconds since the Unix epoch, so they can
be matched with the log lines.

### Redrive

A redrive is a job, not a script: `POST /admin/redrive` with a filter (kind,
error class, stack hash, key), an optional named fix from
`src/messages.js` (`rename-qty-to-quantity`, `default-warehouse`), a rate,
a number of workers and `dryRun`. The job is a consumer group over the
partitioned DLQ, so several workers share the partitions and a crashed
worker's partitions move to another. For each matching open entry it:

1. checks the idempotency key against what this job already replayed (a
   duplicate is discarded: its twin carries the replay);
2. applies the fix and validates the result (still invalid: skip, count);
3. waits for a token from a token bucket (`ratePerSec`), then claims the
   entry, so that a second job running at the same time skips it;
4. publishes the record to `orders.redrive` with the original headers and
   its attempt history, and marks the entry `replaying` with its next commit
   (every 20 entries of a partition, and at the end);
5. when the processor finishes it, the entry becomes `replayed` (done, or
   rejected by a business rule, which is an answer too) and the parked
   records of that key are released, or it is `open` again with the new
   attempt in its history (no second entry). It keeps its original payload,
   so name the same fix in the next redrive.

The dry run reports how many would be replayed, how many are duplicates and
how many are still invalid. It publishes nothing and changes nothing.

### DLQ storm: alert and breaker

A `RateMonitor` counts good and dead-lettered messages in one-second
buckets over a 10 s window. Its **baseline** is a slow moving average of
the quiet buckets only, so a storm does not raise its own baseline. The
alert fires when the window's DLQ ratio is above `max(floor, 10 x
baseline)` (floor 1%) with at least 50 messages and 10 dead letters. The
**storm breaker** has a `RateMonitor` of its own with higher limits, so
that people hear of it before consumption stops: a ratio above `max(5%, 10
x baseline)` with at least 50 messages and 20 dead letters. It counts only
the kinds a pause can help (unknown and transient: a bad deploy or an
outage). Poison is excluded, because a pause does not fix a bad producer,
and a poison burst must not stop good traffic. When it opens, consumers
pause and the messages wait in the log (lag grows, the DLQ does not).
After the cool down it lets a probe of 50 messages through (half open); if
they still fail it opens again with a doubled cool down. A probe that
never gives the breaker an answer (it is parked, or goes to a retry tier)
gives its place back and wakes the workers that found no place left; a
redrive job checks the breakers too, but takes no probe place for the
entries it only reads. A second, **downstream breaker** opens when most
calls to fulfilment fail, so a full outage pauses consumption instead of
filling the retry tiers.

### Retention, size limit and partitions

The DLQ keeps open entries for 14 days (the server expires older ones once a
minute) and at most `maxEntries` of them (100,000 on the server); past the
limit the oldest open entry is **evicted**. Both are counted, logged and
visible in `/metrics`, never silent, because a redrive takes only open
entries: a dropped entry is a message that will not be replayed.

The key of a dropped entry **stays held**. Nothing may overtake its lost
head, so its later events wait in the parking lot (the "alert only" run of
example 6 ends with 3,479 evicted entries and 8,372 parked events). An
operator finds them with `GET /dlq?status=evicted` (or `expired`) and lets the
later events go with a discard by id.

The limits are on open entries only. This lesson keeps closed envelopes, and
every record of its in-memory topics, until the process ends, so its memory
grows with every message. A real broker trims its log by age and size (7 days
in the capacity plan), and a real DLQ index deletes closed entries after a
while.

The DLQ topic has the same number of partitions
as `orders` and is keyed like the source (order id), so entries spread
evenly and a redrive can run one worker per partition.

## Worked examples

`make run-all` prints all of them; `make golden` writes them to
`tests/regression/golden/*.json`, and the regression tests compare every
field. All runs use the virtual clock and fixed seeds, so the numbers
below are the same on every machine.

### 1. Classify, then route (`classification.json`)

Seven orders, three events each, one per failure kind:

```text
ord-good (w-0): valid, downstream healthy
    seq 1: orders => done at 0 s
ord-poison (w-1): OrderCreated sent with qty instead of quantity (bad producer build)
    seq 1: orders => dlq (poison), failures SchemaError at 0 s
    seq 2: orders -> parked => parked, behind dlq dlq-000001
ord-transient (w-5): warehouse w-5 answers 503 for the first 20 s
    seq 1: orders -> retry.5s -> retry.1m => done (transient), failures DownstreamUnavailableError, DownstreamUnavailableError at 65.01 s
    seq 2: orders -> parked -> released => done at 65.01 s
ord-timeout (w-2): first call takes 3 s against a 1 s timeout (the effect still happens)
    seq 1: orders -> retry.5s => done (transient), failures TimeoutError at 6.01 s
ord-oos (w-4): an item is out of stock
    seq 1: orders => rejected (semantic), failures BusinessError OUT_OF_STOCK at 0 s
    seq 2: orders => rejected (semantic), failures BusinessError ORDER_REJECTED at 1.01 s
ord-bug (w-6): the new code throws a TypeError on this OrderCreated
    seq 1: orders => dlq (unknown), failures TypeError at 0 s
ord-exhausted (w-7): warehouse w-7 answers 503 for 20 minutes
    seq 1: orders -> retry.5s -> retry.1m -> retry.10m => dlq (transient), failures DownstreamUnavailableError x4 at 665.01 s
    seq 2: orders -> parked => parked, behind dlq dlq-000003
```

The timed-out call had already shipped; the retry is absorbed by the
downstream's idempotency key, so the order ships once. The rejected order
is not retried at all.

### 2. Visibility timeout and max receive count (`visibility.json`)

| case | receives | effects (duplicate) | DLQ (good messages) |
|---|---|---|---|
| work 45 s, visibility 30 s | 6 | 6 (4) | 2 (2), first at 91 s |
| work 45 s, visibility 30 s, heartbeat every 10 s | 2 | 2 (0) | 0 |
| work 45 s, visibility 60 s | 2 | 2 (0) | 0 |
| poison, visibility 30 s, maxReceiveCount 5 | 14 | 9 (0) | 1 (0), at 150.02 s |
| poison, released at once on failure | 14 | 9 (0) | 1 (0), at 0.02 s |

### 3. Head-of-line blocking and the parking lot (`ordering.json`)

One partition; order A and 30 other orders, 3 events each (1 s apart), a
new order every 300 ms; the downstream answers 503 to order A's
`OrderCreated` for the first 20 s:

| design | other orders p50 | order A applied | order A ends as | lost |
|---|---|---|---|---|
| in place, 10 attempts, backoff 1 s to 8 s | 18.7 s | 1, 2, 3 at 24 s | SHIPPED | 0 |
| retry topics, no parking lot | 6.2 ms | 2 at 1 s, 3 at 2 s, 1 at 65 s | CREATED (wrong) | 0 |
| retry topics + parking lot | 6.2 ms | 1, 2, 3 at 65 s | SHIPPED | 0 |
| parking lot in memory, owner crashes at 30 s | 6.2 ms | 1 at 65 s | CREATED (wrong) | 2 |
| parking lot outside the consumer, owner crashes at 30 s | 6.2 ms | 1, 2, 3 at 65 s | SHIPPED | 0 |

A poison message at the head of a partition: retried in place (4
attempts) the good messages behind it wait 5.6 s at p50; sent to the DLQ at
once they wait 134 ms.

### 4. Backoff and jitter after an outage (`backoff.json`)

1,000 clients fail at t = 0; the service is down until 10 s, then serves
50 calls per 100 ms; base 100 ms, cap 10 s, 30 attempts at most:

| strategy | calls | peak per 100 ms after recovery | overloaded calls | done p50 | done p99 |
|---|---|---|---|---|---|
| fixed 1 s, no backoff | 20,500 | 1,000 | 9,500 | 19.05 s | 29.1 s |
| exponential, no jitter | 17,500 | 1,000 | 9,500 | 102.75 s | 202.8 s |
| exponential, full jitter | 9,449 | 24 | 0 | 13.32 s | 18.9 s |
| exponential, equal jitter | 8,645 | 38 | 0 | 15.01 s | 19.37 s |
| decorrelated jitter | 11,444 | 41 | 0 | 11.88 s | 19.63 s |

Exponential backoff without jitter is the worst of all here: every client
waits the same, longer and longer, and then all of them arrive in the same
100 ms again.

### 5. Envelope, fix-and-replay, rate limits, dedupe (`redrive.json`)

A bad producer build sends 2,000 orders with `qty`. The summary shows one
fingerprint: `2000 x poison SchemaError e160a141 on 2000 keys`. A dry run
without a fix would replay 0 (all still invalid); with
`rename-qty-to-quantity` it would replay 2,000. Then the replay, while live
traffic runs at 400 messages/s against a downstream that serves 800
calls/s (each replay also releases the 2 events parked behind it):

| replay rate | succeeded | back in the DLQ | 503s | live: sent to retry | live p99 | live dead-lettered |
|---|---|---|---|---|---|---|
| unlimited | 666 | 1,334 | 7,556 | 2,539 | 5.0 s | 121 |
| 200/s | 2,000 | 0 | 1,305 | 932 | 64.3 s | 0 |
| 50/s | 2,000 | 0 | 0 | 0 | 32.5 ms | 0 |

Dedupe:

| case | result |
|---|---|
| a producer wrote the same message twice, parking on | 1 DLQ entry (the twin is skipped as a redelivery), 1 effect |
| the same, parking off | 2 DLQ entries, the redrive dedupes 1 by idempotency key, 1 effect |
| 5 timed-out shipments replayed, downstream idempotent | 5 duplicates absorbed, 0 double shipments |
| the same, downstream not idempotent | 5 double shipments |
| a redrive worker crashes before it commits | 1,099 replays for 1,000 entries, 99 absorbed, 1,000 effects |

### 6. DLQ storm (`storm.json`)

400 messages/s for 240 s, 0.2% background poison; a deploy at 120 s makes
40% of messages throw a `TypeError` until the rollback at 180 s; DLQ limit
3,000 entries:

| config | DLQ added | evicted | parked at end | p99 | breaker |
|---|---|---|---|---|---|
| alert only | 6,479 | 3,479 | 8,372 | 1.4 s | none |
| alert + storm breaker | 271 | 0 | 319 | 58.4 s | open 121.2 s, half open 141.2 s, open 141.2 s, half open 181.2 s, closed 181.2 s |

The alert fires 0.27 s after the deploy (limit 0.01, baseline 0.00098).
Without the breaker the DLQ overflows and evicts 3,479 real orders. With
it, the messages wait in the log, and p99 is the price. After 14 days of
retention, 3,000 entries expire 15 days later. DLQ partitions keyed by
order id hold `[33,31,37,31,36,31,34,38]` (max/mean 1.12); keyed by
merchant (Zipf) `[288,1066,178,432,253,105,151,527]` (max/mean 2.84).

### 7. Capacity (`capacity.json`)

See [Capacity planning](#6-capacity-planning) below.

## Real-world examples

These are descriptions of public documentation and talks as I understand
them; check the current documentation before relying on a detail.

* **Amazon SQS** supports a **redrive policy** on a queue: a dead-letter
  queue and a `maxReceiveCount`. When a message has been received that
  many times without being deleted, SQS moves it to the DLQ. SQS also has
  a **redrive allow policy** and a console and API action to move
  messages from a DLQ back to the source queue, with an optional rate
  (messages per second). The visibility timeout and its extension
  (`ChangeMessageVisibility`) work as in example 2.
* **RabbitMQ** has **dead-letter exchanges (DLX)**: a queue argument
  `x-dead-letter-exchange` (and optional routing key) names where a
  message goes when it is rejected without requeue, expires (TTL) or
  overflows the queue length limit. RabbitMQ adds an `x-death` header that
  records the reasons and counts. A common retry pattern chains queues
  with message TTLs that dead-letter back to the work queue, which is the
  tier design of this lesson. Quorum queues also support a delivery limit.
* **Apache Kafka** has no built-in DLQ for plain consumers. The **retry
  topics** pattern (separate topics with growing delays, then a DLQ topic)
  was described publicly by Uber engineering (around 2018) and is now
  built into some frameworks: Spring for Apache Kafka offers non-blocking
  retries with `@RetryableTopic` and a DLT, and Kafka Connect has an
  `errors.deadletterqueue.topic.name` setting for sink connectors.
  Confluent's writing on the pattern points out the same ordering cost as
  example 3.
* **Azure Service Bus** and **Google Cloud Pub/Sub** also provide dead
  lettering with a maximum delivery count; Pub/Sub's dead-letter topics
  are configured per subscription.

## Trade-offs

| choice | ordering per key | latency of healthy messages | consistency and safety | cost |
|---|---|---|---|---|
| in-place retry | kept for free | blocked behind the failing head (p50 69.6 s in the load test) | strong: nothing moves | lag grows; a poison head stalls the partition |
| retry topics, no parking lot | broken (3,513 events out of order, 1,337 orders end in the wrong status) | fast (10.3 ms p50) | weak: later events overwrite | simple |
| retry topics + parking lot outside the consumer | kept | fast (10.4 ms p50) | strong per key; held keys wait up to the 10 min tier (p99 664 s) | a hold table and a parking lot to store and run; up to 7,510 parked events |
| parking lot in memory | kept until a crash | fast | loses parked events on a crash (2 lost in example 3) | cheapest; wrong |
| head dead-lettered, key held (`hold`) | kept | the key waits until a redrive or discard | strict | a held key needs an operator |
| head dead-lettered, key released (`release`) | broken for that key | later events go on | availability first; the replayed head may arrive after its successors | no operator needed |
| storm breaker | kept | everyone waits during a storm (p99 58 s) | no evictions, the DLQ stays small | a pause is visible to customers |
| unlimited redrive | depends on the above | live traffic suffers (p99 5.0 s) | 1,334 replays fail again | fast to run, slow to finish |

Other trade-offs:

* **Number of tiers and their delays.** More tiers catch longer outages
  before the DLQ, at the cost of a longer wait for held keys and more
  topics to run. 5 s, 1 min and 10 min cover a blip, a restart and a short
  incident; longer outages should open a breaker, not fill a tier.
* **What goes to the DLQ at once.** Sending unknown errors to the DLQ at
  once makes a bad deploy visible in seconds; retrying them would hide it
  for 10 minutes. The price is that a rare flaky bug also lands in the DLQ.
* **Envelope size.** A full payload, headers and attempt history make
  entries about 4 KB; storing only a reference is smaller but the source
  topic's retention (7 days here) then limits how long you can replay.
* **Fix-and-replay against fixing the producer.** A named fix in the
  redrive tool is reviewed code; editing payloads by hand is not. Both are
  needed: the producer fix stops new poison, the redrive fix repairs the
  old.

## Back-of-the-envelope

With the assumptions in `src/capacity.js` (2,000 messages/s on average,
peak 4x, 7 ms per message, partitions run at 50% busy):

* per partition: 1000 / 7 x 0.5 = 71.4 messages/s, so 8,000/s at peak
  needs 112 partitions, rounded up to **128**, on **16** instances (8 each);
* retry tiers: 1% transient at peak is **80/s** into the 5 s tier, 30% of
  those (**24/s**) into the 1 min tier, 10% of those (**2/s**) into 10 min;
* DLQ: 1 in 10,000 messages is 172.8 M x 0.0001 = **17,280** entries a day;
  14 days x 4 KB x 3 replicas = **2.97 GB**;
* a storm: 40% of 8,000/s for 10 minutes until a human rolls back is
  **1.92 M** entries (23.6 GB); with a breaker that pauses after 10 s it is
  **32,000**. The DLQ size limit is set from the first number (2.4 M with a
  20% margin) so even an unchecked storm does not evict;
* safe redrive: the downstream is sized for 1.5x peak, so the headroom is
  4,000 calls/s; each replay costs 3 calls (the head and 2 parked events),
  so about **1,333 replays/s**. Replaying 1.92 M entries takes 24 minutes;
* a warehouse outage (1 in 8 warehouses for 10 minutes) holds **200,000**
  keys and parks **400,000** events (1.23 GB).

## Failure modes

* **Poison at the head of a partition.** Retried in place it blocks the
  partition. Here: classified as poison and dead-lettered on the first
  attempt.
* **Retrying business errors.** An out-of-stock order retried as transient
  waits 665 s and lands in the DLQ, where someone replays it, again. Here:
  `BusinessError` goes to `orders.rejected`.
* **Order broken by a retry topic.** Later events overtake their retried
  head. Here: the hold table and the parking lot.
* **Parked events lost on a crash.** A parking lot in the memory of the
  consumer. Here: it is kept outside the consumers (in production, in a
  topic or a table).
* **Visibility timeout shorter than the work.** Duplicates and good
  messages in the DLQ. Here: a heartbeat.
* **Synchronised retries.** No jitter. Here: full jitter by default for
  in-place retry. The tiers have none, but there one consumer per partition
  reads the due records one at a time, so they do not arrive all at once.
* **A dependency that hangs.** Every message for it holds the partition for
  the whole timeout. Here: a timeout on every call, and the downstream breaker
  when most calls fail; one slow warehouse in eight stays below that limit and
  does slow its partitions down.
* **Redrive overload.** An unlimited replay sends the downstream back into
  503 and the replays back to the DLQ. Here: a token bucket.
* **Double effects on replay.** Here: the idempotency key, checked in the
  redrive and in the downstream.
* **DLQ storm.** A bad deploy fills the DLQ and evicts real orders. Here:
  alert on rate against baseline, storm breaker.
* **A full outage filling the tiers.** Here: the downstream breaker pauses
  consumption.
* **A failed replay creating a second entry.** Here: the same entry is
  reopened with the new attempt.
* **A failed replay that nobody can replay again.** The replay fails before
  the redrive worker commits, and the late commit marks the reopened entry
  `replaying` for good. Here: the commit leaves reopened entries open.
* **A half-open breaker with no probes left.** Something takes a probe token
  and never gives an answer, and consumption never starts again. Here: tokens
  come back and wake the waiting workers, and reading the DLQ takes none.
* **A silent DLQ.** Nobody looks at it, and entries expire. Here: depth,
  oldest age and rate are metrics with alerts, and expiry and eviction are
  counted.

## Going deeper: running it at scale

![Scaling: 1. the virtual-clock load test, six designs: end-to-end p50, max consumer lag, events out of order, DLQ and retries; 2. the DLQ storm, dead letters per 5 s and consumer lag over time with and without the storm breaker; 3. DLQ partitions keyed by order (even) and by merchant (one hot partition); 4. the capacity plan at 1x, 10x and 100x](docs/scaling.png)

### 1. Scaling and partitioning

* The `orders` topic is keyed by order id, so all events of one order go to
  one partition and are handled in order by one worker. Scaling is by
  partitions (128 at 1x): each worker owns a few; a rebalance moves
  partitions, and the generation number fences a zombie worker's commits.
* The retry tiers, the redrive topic and the DLQ use the **same key and the
  same partition count**, so everything about one order is in the same
  partition number of every topic. In production, assign the same partition
  numbers of all these topics to the same instance, and give the topics of the
  hold table and the parked events that key and partition count too: then a
  rebalance moves them together. Here each tier and the redrive topic has a
  consumer group of its own with one member, all in one process, and they
  share the hold table in memory.
* Fewer partitions means more keys share a partition and wait behind each
  other: with 4 partitions instead of 8 the load test's p50 goes from
  10.4 ms to 486 ms.
* Keying the DLQ by merchant would put a big merchant's storm in one
  partition (max/mean 2.84 in example 6) and leave one redrive worker with
  most of the work. Key it like the source.

### 2. Consistency model

* At least once everywhere: a record is committed after it is handled, so a
  crash replays it. The fulfilment call carries the idempotency key (the
  original message id, kept through tiers and replays), so a replay is
  absorbed (about 250 duplicates absorbed in each load-test run, 0 double shipments).
* Per-key order is strict while the head is in a tier or the DLQ (`hold`),
  at the price of waiting. A key is never applied out of order in the
  parking-lot designs (0 in every run).
* A DLQ entry becomes `replaying` when the redrive worker commits its
  position, not when it publishes the replay, and `replayed` when the
  processor has finished the replay. So a worker that crashes between two
  commits leaves entries it had already replayed as `open`; the next worker
  of the job replays them again, and the downstream absorbs the second copy
  by its idempotency key (99 of them in example 5). Another job skips them
  as long as the first replay is on its way.

### 3. Failure handling

| failure | how detected | mitigation | test |
|---|---|---|---|
| poison message (bad schema) | `SchemaError` on validation | DLQ at once, key held, later events parked | `bug_poison_message_blocks_partition_with_in_place_retry` |
| downstream 503 or timeout | `DownstreamUnavailableError`, `TimeoutError` | tiers 5 s, 1 min, 10 min (fixed delays), then DLQ | `pipeline.test.js` transient tests, example 1 |
| business rule (out of stock) | `BusinessError` | `orders.rejected`, never retried | `bug_business_error_retried_as_transient` |
| bug in new code | `TypeError` (unknown) | DLQ at once, one stack hash, storm breaker | `bug_dlq_storm_fills_dlq_without_breaker` |
| later event overtakes its retried head | out-of-order count, wrong final status | hold table and parking lot | `bug_retry_topic_breaks_per_key_order_without_parking_lot` |
| consumer crash with parked events | lost events | parking lot kept outside the consumer | `bug_in_memory_parking_lot_loses_messages_on_crash` |
| visibility timeout shorter than work | duplicate effects, receive count | heartbeat extends the timeout | `bug_visibility_timeout_shorter_than_work_dead_letters_good_message` |
| synchronised retries | peak calls per 100 ms | full jitter (in-place retry) | `bug_retry_without_jitter_synchronises_clients` |
| redrive overloads downstream | 503 count, live p99, `redrive_replays_per_second` | token bucket, max 2,000/s per job on the API | `bug_redrive_without_rate_limit_overloads_downstream` |
| replay applies an effect twice | duplicate effects | idempotency key in redrive and downstream | `bug_replay_without_idempotency_ships_twice` |
| producer wrote the same message twice | two DLQ entries for one key | dedupe by idempotency key | `bug_redrive_dedupe_by_idempotency_key_when_a_producer_wrote_twice` |
| poison burst pauses everyone | breaker state | poison excluded from the storm breaker | `bug_poison_burst_pauses_consumer` |
| failed replay | entry status | reopen the same entry, attempt added; a later commit leaves it open | `bug_failed_replay_creates_a_second_dlq_entry`, `bug_paced_replay_that_fails_again_is_lost_as_replaying` |
| two redrive jobs at the same time | replays per entry | an entry is claimed until its replay has an outcome | `bug_two_running_jobs_replay_the_same_entry` |
| half-open breaker without probe tokens | `breaker_state` stays 2, lag grows | tokens come back and wake the workers; reading the DLQ takes none | `bug_redrive_spends_the_probe_budget_of_a_half_open_breaker`, `bug_refunded_probe_token_wakes_nobody` |
| DLQ storm | DLQ ratio above 10x baseline | alert, storm breaker pauses consumers | `breaker.test.js`, example 6 |
| full downstream outage | most calls fail | downstream breaker pauses consumption | load test row "+ downstream breaker" |
| DLQ full | `dlq_evicted_total` | size limit from the capacity plan, alert on eviction, discard by id to free the key | `dlq.test.js`, `pipeline.test.js` |
| redrive worker crash | replayed again count | consumer group, dedupe, status on commit | `redrive.test.js`, example 5 (golden) |

### 4. Observability

`GET /metrics` (Prometheus text format) includes:

* `dlq_depth`, `dlq_depth_by_kind{kind}`, `dlq_oldest_message_age_seconds`
* `dlq_dead_lettered_total{kind,error_class}`, `dlq_evicted_total`,
  `dlq_expired_total`, `dlq_reopened_total`, `dlq_discarded_total`
* `redrive_replayed_total`, `redrive_succeeded_total`,
  `redrive_replays_per_second`, `redrive_rate_limit_per_second`,
  `redrive_jobs_running`
* `retries_scheduled_total{tier}`, `in_place_retries_total`,
  `parked_messages`, `held_keys`, `consumer_lag_messages{topic}`
* `breaker_state{breaker}` (0 closed, 1 open, 2 half open),
  `breaker_opened_total`, `consumer_paused` (1 only for a pause by an
  operator), `dlq_storm_alert_firing`, `dlq_rate_ratio`, `dlq_rate_baseline`
* `downstream_calls_total{result}`, `duplicates_absorbed_total`,
  `message_end_to_end_seconds{outcome}` and `downstream_call_seconds`
  histograms, `http_requests_total{route,status}`,
  `http_request_duration_seconds{route}`

Every log line is one JSON object, and every line about a request or a
message has the request id (a breaker that changes state, the storm alert and
the start of the server belong to none). The id given to
`POST /orders` travels in the message headers, so the request, the
dead-lettering and the replay share it (real output, `LOG=1`):

```json
{"ts":"2026-12-18T01:30:39.923Z","level":"info","msg":"request","service":"http","requestId":"demo-2","method":"POST","route":"orders_post","status":202,"ms":3.34}
{"ts":"2026-12-18T01:30:39.925Z","level":"warn","msg":"dead-lettered","service":"order-processor","requestId":"demo-2","messageId":"msg-000001","key":"ord-demo2","topic":"orders","partition":4,"offset":0,"dlqId":"dlq-000001","kind":"poison","error":"SchemaError","stackHash":"e160a141","attempts":1}
{"ts":"2026-12-18T01:30:40.232Z","level":"info","msg":"redrive started","service":"http","requestId":"ops-7","job":"job-1","filter":{"errorClass":"SchemaError"},"fix":"rename-qty-to-quantity","ratePerSec":50,"workers":1,"dryRun":false}
{"ts":"2026-12-18T01:30:40.234Z","level":"info","msg":"succeeded","service":"order-processor","requestId":"demo-2","messageId":"msg-000001","key":"ord-demo2","topic":"orders.redrive","partition":4,"offset":0,"where":"redrive","attempts":2}
```

SLIs, SLOs and alerts:

| SLI | SLO | alert |
|---|---|---|
| end-to-end latency of healthy messages | p99 under 1 s over 30 days | p99 over 1 s for 10 minutes |
| messages applied out of order per key | 0 | any |
| DLQ rate (dead letters / messages) | under 0.01% over a day | ratio above max(1%, 10x baseline) over a 10 s window (`dlq_storm_alert_firing`): page |
| oldest open DLQ entry | under 24 hours | `dlq_oldest_message_age_seconds` over 24 h: ticket; over 10 days (4 days before expiry): page |
| DLQ depth | under the size limit | over 50% of the limit: page; any `dlq_evicted_total` increase: page |
| redrive impact on live traffic | live p99 within SLO during a redrive | live p99 over 1 s while `redrive_jobs_running` > 0: lower the rate |
| consumption paused (by an operator or a breaker) | under 5 minutes per incident | `consumer_paused` is 1 or any `breaker_state` is not 0 for 5 minutes: page |
| held keys | under 1% of active orders | `held_keys` rising for 30 minutes |

### 5. Load test

`make load-test` runs (a) the simulation on a virtual clock, compared with
`tests/regression/golden/load_test.json`, and (b) a short real HTTP run.

(a) Deterministic: 400 messages/s (133.3 orders/s, Poisson, 3 events each)
for 300 s, run to 1,200 s; 8 partitions; downstream 3 ms + exp(4 ms),
2,000 calls/s; injected: downstream down 60 to 90 s, 200 poison orders at
120 s, warehouse w-3 down 150 to 270 s, 0.2% slow calls, 0.5% out of
stock. Six designs on the same traffic:

| config | done % | DLQ | rejected | p50 | p95 | p99 | max lag | retries 5s/1m/10m | out of order | wrong status | max parked |
|---|---|---|---|---|---|---|---|---|---|---|---|
| naive: retry everything in place | 98.08 | 2304 | 0 | 69.6 s | 115 s | 121.8 s | 48107 | 0/0/0 (in place 7199) | 482 | 0 | 0 |
| classified, transient retried in place | 98.05 | 1786 | 561 | 25.9 s | 87.8 s | 94.4 s | 38218 | 0/0/0 (in place 5049) | 510 | 0 | 0 |
| retry topics, no parking lot | 99.36 | 205 | 567 | 10.3 ms | 65 s | 665 s | 179 | 18481/16067/2828 | 3513 | 1337 | 0 |
| retry topics + parking lot | 99.02 | 201 | 576 | 10.4 ms | 65 s | 664.2 s | 205 | 7017/6094/1024 | 0 | 0 | 7510 |
| retry topics + parking lot + downstream breaker | 99.02 | 201 | 576 | 11.9 ms | 58.8 s | 664.2 s | 11966 | 2863/2102/1016 | 0 | 0 | 4415 |
| retry topics + parking lot, 4 partitions | 99.02 | 201 | 576 | 486.4 ms | 65 s | 664.5 s | 884 | 7101/6189/1021 | 0 | 0 | 7791 |

How to read it: in place, the naive design retries the out-of-stock orders
and the poison too, so its DLQ is the largest and nothing is rejected;
both in-place designs block partitions for tens of seconds (p50) and
still apply some events out of order (an exhausted head is dead-lettered
and its successors go on). Retry topics bring the p50 down to 10 ms, and
without a parking lot pay with 1,337 orders in the wrong final status.
The parking lot fixes order and halves the retries (parked events are not
tried while their head waits). The downstream breaker cuts retries again
by pausing during the 30 s full outage (lag grows to 11,966 instead). The
p99 of 664 s is the held keys of warehouse w-3 waiting for the 10 minute
tier: that is the documented price of strict order.

DLQ storm on the same traffic (0.2% background poison, a deploy at 150 s
makes 40% throw a `TypeError` until the rollback at 210 s, DLQ limit
5,000):

| config | done % | DLQ added | evicted | parked at end | p99 | max lag | alert after s | breaker opens | paused s |
|---|---|---|---|---|---|---|---|---|---|
| bad deploy, alert only | 87.28 | 6350 | 1350 | 8365 | 1348.8 ms | 182 | 0.2 | downstream 0 | 0 |
| bad deploy, alert + storm breaker | 99.19 | 194 | 0 | 207 | 58.1 s | 23825 | 0.2 | storm 2, downstream 0 | 60 |

The simulation takes about 5 s of wall time.

(b) A sample real HTTP run (**machine-dependent**; only correctness is
checked): 16 clients post 3,000 messages from 1,000 orders to a real
server on 127.0.0.1 (tier delays scaled by 0.01), with 1 in 20 first
calls answering 503, 10 out-of-stock and 10 poison orders; then a redrive
at 500/s with 2 workers fixes and replays the poison:

| clients | messages | POST req/s | POST p50 ms | POST p95 ms | POST p99 ms | end-to-end p50 ms | p95 ms | p99 ms | quiet after s | redrive s |
|---|---|---|---|---|---|---|---|---|---|---|
| 16 | 3000 | 1643 | 7.96 | 18.93 | 30.45 | 57.17 | 214.72 | 343.38 | 2.03 | 0.08 |

```text
OK: 3000 messages from 1000 orders; 153 transient 503s went through the 5 s tier, 10 out-of-stock orders rejected, 10 poison orders dead-lettered with their 20 later events parked, then fixed and replayed; every order SHIPPED or REJECTED in order, DLQ and parking lot empty, /metrics adds up
```

(On a shared 4-core machine; the real run was repeated 10 times in a row
with the same result.)

### 6. Capacity planning

From `src/capacity.js` (`capacity.json`); the assumptions are listed in
the file and in the image above.

| scale | peak msg/s | partitions | instances | write MB/s (x3) | main log TB (7 d) | tiers msg/s | DLQ/day | DLQ kept | storm, no breaker | with breaker | DLQ limit | safe redrive/s | held keys / parked (warehouse outage) |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 1x | 8,000 | 128 | 16 | 24.6 | 3.72 | 80/24/2 | 17,280 | 2.97 GB | 1,920,000 | 32,000 | 2,400,000 | 1,333 | 200,000 / 400,000 |
| 10x | 80,000 | 1,120 | 140 | 245.8 | 37.16 | 800/240/24 | 172,800 | 29.73 GB | 19,200,000 | 320,000 | 23,100,000 | 13,333 | 2 M / 4 M |
| 100x | 800,000 | 11,200 | 1,400 | 2,457.6 | 371.59 | 8,000/2,400/240 | 1,728,000 | 297.27 GB | 192,000,000 | 3,200,000 | 230,400,000 | 133,333 | 20 M / 40 M |

### What changes at 10x and 100x

At **10x** (80,000 messages/s at peak):

* the numbers grow linearly, but a storm without a breaker is now 19.2 M
  entries (236 GB): the storm breaker is no longer optional, and the DLQ
  size limit must be set from the capacity plan, not left at a default;
* 1,120 partitions on one cluster is fine, but one consumer group of 140
  instances rebalances often; use cooperative (incremental) rebalancing so
  a deploy does not stop every partition, and keep the hold table in a
  compacted topic so it moves with the partition;
* the redrive needs a per-partition rate as well as a global one, and the
  safe rate (13,333/s) must be read from the downstream's real headroom at
  the time of the replay, not from a config file;
* triage by hand stops working: 172,800 entries a day must be grouped by
  stack hash, and each group gets an owner and a ticket automatically.

At **100x** (800,000 messages/s):

* one cluster and one consumer group per topic is no longer practical:
  split by region or by merchant cell, each with its own tiers, parking
  lot and DLQ, so a storm or a hot key stays in one cell;
* the 10 minute tier holds 240 messages/s and a warehouse outage holds 20 M
  keys and parks 40 M events (123 GB): the parking lot needs its own
  storage budget and a policy (`release` after a time limit) for keys that
  wait too long;
* 1.7 M DLQ entries a day at 297 GB kept means the envelope should store a
  payload reference plus a hash for large messages, with tiered storage for
  old entries;
* the storm signal needs to be per cell and per producer version, because
  a 0.01% baseline over 800,000/s hides a bad deploy that only one cell or
  one merchant sees.

## API

All bodies are JSON. Admin routes need `X-Admin-Token` (default
`dev-admin-token`; set `ADMIN_TOKEN`). Every response carries
`X-Request-Id` (the one sent, or a new one).

| method and path | what it does |
|---|---|
| `POST /orders` | publish one order event (plays a producer: no schema check, so poison can be sent); `orderId` must match `ord-[0-9a-z]{1,16}`; 202 `{messageId, requestId, topic, partition, offset}` |
| `GET /orders/{id}` | what fulfilment applied, whether the key is held (head in a tier or the DLQ) and how many events are parked, and its open DLQ entries |
| `GET /dlq` | open entries; filters `kind`, `errorClass`, `stackHash`, `key`, `status`, `limit` (1 to 500) |
| `GET /dlq/summary` | open entries grouped by fingerprint (kind, class, stack hash) with counts and a sample message |
| `GET /dlq/{dlqId}` | one envelope, with how many events wait behind it |
| `GET /health` | strategy, partitions, tiers, breakers, pause state, DLQ depth, lag |
| `GET /metrics` | Prometheus text format |
| `POST /admin/redrive` | start a job `{filter, fix, ratePerSec (default 50, 1 to 2000), workers (1 to 16), dryRun, maxMessages}`; `filter` takes `kind`, `errorClass`, `stackHash`, `key`; 202 with `Location`, 400 for a field it does not know (a typo must not widen the job or make a dry run real) |
| `GET /admin/redrive/{jobId}` | the job's progress |
| `POST /admin/dlq/{dlqId}/discard` | drop one entry (open, evicted or expired) and release what is parked behind it; 404 once a replay of it is on its way |
| `POST /admin/downstream` | `{"down": true}` or `{"warehouse": "w-3", "down": true}` |
| `POST /admin/consumers/pause`, `/resume` | pause or resume consumption |
| `POST /admin/bug` | `{"rate": 0.4}` plays a bad deploy (40% `TypeError`); `{"rate": null}` rolls back |

## How to run

Requires Node.js 22. No `npm install`: there are no dependencies. The
folder is self-contained (nothing depends on where it sits in the repo).

```bash
make test        # unit + integration + regression (about 9 s)
make run         # the pipeline and the API on http://127.0.0.1:18129
make run-all     # print every worked example, then start the server, post a good and a poison event, check both
make load-test   # the virtual-clock simulation (checked against the golden file), then a real HTTP run
make golden      # regenerate tests/regression/golden/*.json (only when a change is intended)
```

`make run` uses the real tier delays (5 s, 1 min, 10 min); `TIER_SCALE=0.01
make run` makes them 50 ms, 600 ms and 6 s for a demo. `LOG=1 make run`
prints the JSON log lines.

With `make run` in one terminal:

```bash
B=http://127.0.0.1:18129
T='X-Admin-Token: dev-admin-token'

# A good event and a poison one (qty instead of quantity), then a later event of the poisoned order
curl -s -X POST -H 'content-type: application/json' -H 'X-Request-Id: demo-1' \
  -d '{"orderId":"ord-demo1","type":"OrderCreated","seq":1,"warehouse":"w-1","items":[{"sku":"sku-1","quantity":2}]}' $B/orders
curl -s -X POST -H 'content-type: application/json' -H 'X-Request-Id: demo-2' \
  -d '{"orderId":"ord-demo2","type":"OrderCreated","seq":1,"warehouse":"w-2","items":[{"sku":"sku-1","qty":2}]}' $B/orders
curl -s -X POST -H 'content-type: application/json' \
  -d '{"orderId":"ord-demo2","type":"OrderPaid","seq":2,"warehouse":"w-2"}' $B/orders

# Look at the order and the DLQ
curl -s $B/orders/ord-demo2
curl -s $B/dlq/summary
curl -s "$B/dlq?errorClass=SchemaError&limit=1"

# Dry run, then fix and replay at 50/s
curl -s -X POST -H "$T" -H 'content-type: application/json' \
  -d '{"filter":{"errorClass":"SchemaError"},"fix":"rename-qty-to-quantity","dryRun":true}' $B/admin/redrive
curl -s -X POST -H "$T" -H 'content-type: application/json' \
  -d '{"filter":{"errorClass":"SchemaError"},"fix":"rename-qty-to-quantity","ratePerSec":50}' $B/admin/redrive
curl -s -H "$T" $B/admin/redrive/job-2
curl -s $B/orders/ord-demo2

curl -s $B/health
curl -s $B/metrics | grep -E '^(dlq_depth|dlq_oldest|redrive_|parked_messages|consumer_paused)'

# Play a bad deploy and watch the storm breaker open (storm: open, lag grows), then roll back
curl -s -X POST -H "$T" -H 'content-type: application/json' -d '{"rate":0.4}' $B/admin/bug
for i in $(seq 1 200); do
  curl -s -o /dev/null -X POST -H 'content-type: application/json' \
    -d '{"orderId":"ord-storm'$i'","type":"OrderCreated","seq":1,"warehouse":"w-1","items":[{"sku":"sku-1","quantity":1}]}' $B/orders
done
curl -s $B/health
curl -s -X POST -H "$T" -H 'content-type: application/json' -d '{"rate":null}' $B/admin/bug
sleep 31; curl -s $B/health   # after the 30 s cool-down the probe succeeds: storm closed, lag 0
```

Real output (shortened where marked):

```text
{"messageId":"msg-000001","requestId":"demo-1","topic":"orders","partition":6,"offset":0}
{"messageId":"msg-000002","requestId":"demo-2","topic":"orders","partition":4,"offset":0}
{"messageId":"msg-000003","requestId":"...","topic":"orders","partition":4,"offset":1}

{"orderId":"ord-demo2","applied":null,"held":{"state":"dlq","head":"msg-000002","parked":1},"dlq":[{"dlqId":"dlq-000001","type":"OrderCreated","kind":"poison","class":"SchemaError"}]}
{"depth":1,"oldestAgeSec":0.027,"groups":[{"kind":"poison","class":"SchemaError","stackHash":"e160a141","count":1,"oldestAt":1798365246927.549,"sample":"schema: items[0].quantity: required integer 1 to 1000","keys":1}],"stats":{...}}
{"total":1,"returned":1,"entries":[{"dlqId":"dlq-000001","messageId":"msg-000002",...,"parkedBehind":1}]}

{"id":"job-1","state":"done",...,"dryRun":true,"read":1,"matched":1,"skippedStatus":0,"deduped":0,"stillInvalid":0,"wouldReplay":1,"replayed":0,...}
{"id":"job-2","state":"done",...,"dryRun":false,"read":1,"matched":1,...,"replayed":1,...,"outcomes":{"published":1,"succeeded":0,...}}
{"id":"job-2","state":"done",...,"replayed":1,...,"outcomes":{"published":0,"succeeded":1,"retrying":0,"failedAgain":0,"rejected":0},"elapsedSec":0}
{"orderId":"ord-demo2","applied":{"orderId":"ord-demo2","status":"PAID","lastSeq":2,"shipments":0},"held":null,"dlq":[]}

{"status":"ok","strategy":"retry-topics","parking":true,"partitions":8,"tiers":["5s","1m","10m"],"paused":false,"breakers":{"storm":"closed","downstream":"closed"},"dlqDepth":0,"lag":{"orders":0,"orders.retry.5s":0,"orders.retry.1m":0,"orders.retry.10m":0,"orders.redrive":0}}
consumer_paused 0
dlq_depth 0
dlq_depth_by_kind{kind="poison"} 0
dlq_depth_by_kind{kind="transient"} 0
dlq_depth_by_kind{kind="unknown"} 0
dlq_oldest_message_age_seconds 0
parked_messages 0
redrive_jobs_running 0
redrive_rate_limit_per_second 0
redrive_replayed_total 1
redrive_replays_per_second 0.1
redrive_succeeded_total 1

{"bugRate":0.4}
{"status":"ok",...,"paused":false,"breakers":{"storm":"open","downstream":"closed"},"dlqDepth":21,"lag":{"orders":150,...}}
{"bugRate":null}
{"status":"ok",...,"paused":false,"breakers":{"storm":"closed","downstream":"closed"},"dlqDepth":21,"lag":{"orders":0,...}}
```

The replayed `OrderCreated` was applied, and the parked `OrderPaid` was
released after it, so the order ends as `PAID` with `lastSeq` 2. The bad
deploy left 21 dead letters before the storm breaker opened (the exact number
depends on timing); the other events waited in the log and were processed
after the rollback.

## Tests

```text
tests/
  helpers.js
  unit/          broker, backoff, errors, breaker, dlq, visibility, downstream,
                 pipeline, redrive, observability, simulation
  integration/   http.test.js (real server on 127.0.0.1, port 0, tier delays x0.01)
                 load.test.js (the real HTTP load run, smaller)
  regression/    golden.test.js (every worked example and the load test against
                 tests/regression/golden/*.json, and the headline numbers this README quotes)
                 bugs.test.js (one test per bug, named bug_...)
```

122 tests, about 9 s. Everything runs on the virtual clock with fixed
seeds except the integration tests, which poll the server's state and
never assert on wall-clock speed.

The named bug regressions in `tests/regression/bugs.test.js`. The first group
shows the bug with the fix turned off and its absence with the fix on:

* `bug_poison_message_blocks_partition_with_in_place_retry`
* `bug_retry_topic_breaks_per_key_order_without_parking_lot`
* `bug_in_memory_parking_lot_loses_messages_on_crash`
* `bug_visibility_timeout_shorter_than_work_dead_letters_good_message`
* `bug_redrive_without_rate_limit_overloads_downstream`
* `bug_replay_without_idempotency_ships_twice`
* `bug_retry_without_jitter_synchronises_clients`
* `bug_dlq_storm_fills_dlq_without_breaker`
* `bug_business_error_retried_as_transient`

The second group has no switch for the bug and checks that it stays away:

* `bug_redrive_dedupe_by_idempotency_key_when_a_producer_wrote_twice`
* `bug_poison_burst_pauses_consumer`
* `bug_failed_replay_creates_a_second_dlq_entry`
* `bug_paced_replay_that_fails_again_is_lost_as_replaying`
* `bug_two_running_jobs_replay_the_same_entry`
* `bug_redrive_spends_the_probe_budget_of_a_half_open_breaker`
* `bug_refunded_probe_token_wakes_nobody`

## Further reading

* Amazon SQS Developer Guide: "Using dead-letter queues in Amazon SQS",
  "Amazon SQS visibility timeout", and the DLQ redrive section.
* RabbitMQ documentation: "Dead Letter Exchanges" (`x-dead-letter-exchange`,
  the `x-death` header) and "Quorum queues" (delivery limit).
* Uber Engineering blog: "Building Reliable Reprocessing and Dead Letter
  Queues with Apache Kafka" (2018).
* Spring for Apache Kafka reference: "Non-Blocking Retries" (`@RetryableTopic`).
* Apache Kafka Connect documentation: error handling and
  `errors.deadletterqueue.topic.name`.
* Marc Brooker, "Exponential Backoff And Jitter", AWS Architecture Blog
  (2015), and "Timeouts, retries, and backoff with jitter", Amazon Builders'
  Library.
* Gregor Hohpe and Bobby Woolf, *Enterprise Integration Patterns*:
  Dead Letter Channel, Invalid Message Channel, Message Expiration.
* In this repo: [the basic version](../../../designpatterns/nodejs/microservices/deadletterqueue/),
  [retry-backoff](../../patterns/retry-backoff/),
  [circuit-breaker](../../patterns/circuit-breaker/),
  [idempotency-keys](../../patterns/idempotency-keys/),
  [rabbitmq-routing](../rabbitmq-routing/),
  [kafka-partitions-consumer-groups](../kafka-partitions-consumer-groups/),
  [event-driven](../../architectures/event-driven/).
