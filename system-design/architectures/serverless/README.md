# Serverless architecture (Node.js)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/nodejs--system-design-architectures-serverless.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/nodejs.yml)

Author: Animesh Kumar Dubey

A small shop has a product page, an order form, a card payment, a
checkout that reserves stock for every item, and a nightly report. Most of
the day it serves a few hundred requests a second; twice a day a
newsletter or a flash sale sends fifteen times that for twenty minutes;
at night almost nothing. A fleet of always-on servers must be sized for
the spike and is idle most of the time, or sized for the average and falls
over in the spike. In a **serverless** (function-as-a-service) architecture
the team writes functions, and a platform runs one copy of a function per
concurrent request, starts more as traffic grows, stops them when it falls
(down to zero), and bills per request and per millisecond. That buys
elasticity and no idle bill, and costs new problems this lesson builds and
measures: the **cold start** a request pays when no warm copy is free,
**concurrency limits** that answer 429 when the account or a function is
full (and a batch job that starves the API of them), **at-least-once**
delivery that charges a card twice unless the handler is idempotent in the
right way, **database connections** exhausted by thousands of short-lived
copies, per-key **ordering** on a partitioned queue, fan-out through an
**orchestrator**, and a bill that is cheaper than a fleet at low traffic
and dearer at high traffic (the break-even is in this lesson, with the
numbers).

There is no basic serverless lesson in this repo. The building blocks it
uses each have a basic version in
[designpatterns/nodejs/microservices](../../../designpatterns/nodejs/microservices/):
[apigateway](../../../designpatterns/nodejs/microservices/apigateway/),
[retry](../../../designpatterns/nodejs/microservices/retry/),
[deadletterqueue](../../../designpatterns/nodejs/microservices/deadletterqueue/),
[idempotentconsumer](../../../designpatterns/nodejs/microservices/idempotentconsumer/)
and [ratelimiter](../../../designpatterns/nodejs/microservices/ratelimiter/).
This lesson is the production-scale version: it builds the platform
itself, locally, in plain Node.js 22 with no dependencies:

* a **function runtime** ([src/platform.js](src/platform.js)): one
  request per instance, a warm pool (most recently used first), cold
  starts with the **init** phase and the **handler** phase measured and
  billed separately, scale to zero after an idle timeout, **per-function
  and account concurrency limits** (429 with a reason), **reserved**
  concurrency (a cap and a guarantee), **provisioned** concurrency
  (pre-initialised copies), a scaling-rate limit, a **timeout** that kills
  the copy, a **memory limit** with a leak that grows across warm calls,
  and memory that buys CPU;
* an **API gateway** on `node:http` ([src/http.js](src/http.js)) that maps
  routes to functions and outcomes to HTTP (429 with `Retry-After`, 502,
  504) and returns the cold-start and billing headers;
* **asynchronous invocation** ([src/async.js](src/async.js)): an internal
  queue, two retries one and two minutes after a failure, throttles that
  wait without using up an attempt, a **maximum event age**, and a
  **dead-letter queue** with the reason;
* a **partitioned message queue** with an event source mapping
  ([src/queue.js](src/queue.js)): visibility timeout, partial batch
  failures, `maxReceives` to the DLQ, unordered mode and **ordered lanes**
  (per-key order), and a sticky lane-to-consumer assignment that moves as
  few lanes as possible when consumers are added;
* the **double-charge bug** and its fix ([src/idempotency.js](src/idempotency.js)):
  four causes of duplicate deliveries against four handler designs, and
  the **refund** that takes a charge back exactly once;
* **database connections** ([src/db.js](src/db.js)): a pool per instance
  against a **connection proxy**;
* a **step-functions-style orchestrator** ([src/orchestrator.js](src/orchestrator.js)):
  tasks, a parallel map with `maxConcurrency`, retries, catch and
  compensation, and transitions counted as the billing unit;
* a **cost model** ([src/cost.js](src/cost.js)) per request and per
  GB-second against an always-on container fleet, with the break-even;
* JSON logs with one `REPORT` line per invocation that runs and a
  request id, `GET /metrics` in Prometheus text, a deterministic
  **virtual-clock load test** (spiky traffic, cold starts, throttles,
  cost, queue consumers), a short real HTTP load run, and a capacity plan
  at 1x, 10x and 100x.

Every timing in the worked examples and the simulation comes from a
seeded model on a virtual clock (`SimClock`), so those numbers are the
same on every machine; the real HTTP runs and the curl output differ. The
same code runs on real timers behind HTTP.

## When to use it, and when not to

**Use it when:**

* Traffic is **spiky or low**: a few requests a minute, office hours
  only, a daily batch, a burst after a newsletter. Scale to zero means no
  bill for idle time, and scale-out takes seconds without capacity
  planning. In this lesson serverless is cheaper than two always-on
  containers below about **20.7 requests a second** for a typical API
  function.
* The work is **event-shaped**: a file arrives, a message lands on a
  queue, a webhook fires, a schedule ticks. The platform's triggers,
  retries and dead-letter queues are the plumbing you would otherwise
  build (see [event-driven](../event-driven/)).
* A small team wants to ship **without operating servers**: no OS
  patching, no autoscaling policies, no capacity for the spike.
* Tasks are **short** (milliseconds to a few minutes) and **stateless**
  between invocations, with state in a database, a cache or object
  storage.

**Do not use it (or not only it) when:**

* Traffic is **high and steady**. Past the break-even an always-on fleet
  costs a fraction (at 1,000 requests a second in this lesson: $4,277 a
  month serverless against $1,638 for containers), and at 100x the gap is
  about $250,000 a month (see capacity planning).
* Latency matters at **p99.9** and you cannot pay for provisioned
  concurrency: cold starts are the tail (worked example 1, load test).
* Work runs **long** (past the platform's maximum duration, 15 minutes on
  AWS Lambda at the time of writing) or needs a **long-lived connection**
  (WebSocket servers, streaming), local disk, GPUs, or a large in-memory
  cache that must stay warm.
* The code talks to a **relational database** that cannot take thousands
  of short-lived connections and you have no proxy (worked example 4).
* You need **predictable cost per month** more than cost per request.
  Two common middle grounds are containers that scale to zero (for
  example Cloud Run or Knative), which keep the scale-out but serve many
  requests per instance, and a modular monolith on a small fleet (see
  [microservices vs modular monolith](../microservices-vs-modular-monolith/)).

### Requirements

**Functional**

* `GET /api/products/{id}` runs `get-product` synchronously and returns
  the product with `X-Cold-Start`, `X-Init-Duration-Ms`, `X-Duration-Ms`,
  `X-Billed-Duration-Ms` and `X-Instance-Id`.
* `POST /api/orders` runs `create-order`: validates, stores the order and
  puts a payment message on the `payments` queue. A repeated `POST` with
  the same `orderId` answers the same order with `replayed: true`.
* The `charge` function consumes the `payments` queue in batches and
  charges each order **exactly once** at the card provider, whatever the
  queue redelivers.
* `POST /api/checkout` starts a workflow: validate, reserve stock for
  every item in parallel, charge, notify. A failed checkout leaves
  nothing behind: if a reservation fails it releases the stock that was
  reserved and charges nothing; if the charge step or `notify` fails for
  good it **refunds** the card first (also when the charge step timed out
  after the card network had charged) and then releases the stock. The
  refund happens **once**, however often it is retried, and closes the
  order id. A repeated `POST` with the same `orderId` returns the
  execution that is running or has succeeded.
* `POST /functions/{name}/invocations` with `X-Invocation-Type: Event`
  queues an asynchronous invocation (202) that is retried and
  dead-lettered by the platform.
* Admin endpoints change reserved and provisioned concurrency and inject
  faults; `GET /health`, `GET /metrics` and `GET /logs/{requestId}`
  observe it.

**Non-functional** (the numbers the simulation and capacity plan check)

* Absorb a 15x step spike (200 to 3,000 requests a second) with **0
  throttles** and **under 1% cold starts** (simulation: 0.85%).
* Warm p99 under **100 ms** for `get-product` (simulation: 92.53 ms);
  overall p99 under **150 ms** (112.95 ms); p99.9 under **150 ms** with
  provisioned concurrency (121.31 ms).
* An API function must keep answering when a batch job floods the
  account: throttles under **1%** with a reservation (0.3%).
* **Zero** double charges across all four causes of duplicate delivery.
* The database (100 connections) is never asked for more than it has:
  **0** connection errors at 1,500 requests a second through the proxy.
* Per-key order on an ordered queue (load test, 8 partitions x 4 lanes):
  **0** inversions; message age under **300 ms** at p99 at 2,000 messages
  a second (247.32 ms).
* At 1x (100 million requests a day, peak 4,630 a second): account
  concurrency limit of at least **1,374**, database connections **167**
  through a proxy, cost about **$5,000 a month**.

## Architecture

![Architecture of the local serverless platform: callers (producers, on call, the shop app) reach the HTTP front door (platform API and API gateway); the scheduler finds a concurrency unit, takes a warm instance or cold-starts one, enforces the account, reserved and burst limits, and the idle reaper scales to zero, with the measured noisy neighbour beside the limits; the async invoker retries and dead-letters; the shop's functions run on instances; below, the checkout workflow and the payments queue with its poller, which invoke functions too, and the state: charging exactly once and the database behind a proxy](docs/architecture.png)

*Every measured number in the images is read from the golden files in
[tests/regression/golden/](tests/regression/golden/) by
[architectures_serverless.py](../../tools/diagrams/architectures_serverless.py).*

```mermaid
flowchart LR
  subgraph Callers
    B[Browser or app]
    S[Scheduler or another service]
  end
  subgraph Front["HTTP front door (src/http.js)"]
    GW["API gateway: route, request id, 429 / 502 / 504"]
    PA["Platform API: invoke, concurrency, faults"]
  end
  subgraph Platform["Function platform (src/platform.js)"]
    SCH["Scheduler: account limit, reserved, burst"]
    WARM["Warm pool, most recently used first"]
    COLD["Cold start: init, then handler"]
    REAP["Idle reaper: scale to zero"]
  end
  subgraph Functions["Shop functions (src/functions.js)"]
    GP[get-product]
    CO[create-order]
    CH[charge]
    WF["validate, reserve, notify, refund, release"]
    RP[report]
  end
  AI["Async invoker: retries, max event age, DLQ"]
  Q[("payments queue: 4 partitions, unordered")]
  ESM["Event source mapping: batches, partial failures"]
  ORC["Orchestrator: map, retry, catch"]
  PX["Connection proxy: up to 20 connections"]
  DB[("Database: 100 connections")]
  IDEM[("Idempotency store")]
  PSP["Card provider: idempotency keys"]
  DLQ[("Dead-letter queues")]

  B --> GW
  S --> PA
  GW --> SCH
  PA --> SCH
  PA --> AI
  GW --> AI
  AI --> SCH
  SCH --> WARM
  SCH --> COLD
  REAP --> WARM
  SCH --> GP
  SCH --> CO
  SCH --> CH
  SCH --> WF
  SCH --> RP
  CO --> Q
  Q --> ESM --> CH
  GW --> ORC --> SCH
  GP --> PX
  CO --> PX
  PX --> DB
  CH --> IDEM
  CH --> PSP
  WF -->|refund closes the order| IDEM
  WF -->|refund with its own key| PSP
  AI --> DLQ
  Q --> DLQ
```

One process holds the whole platform. The gateway gives every request a
request id (yours in `X-Request-Id` if it is safe, a new one otherwise)
and asks the platform to invoke a function. The scheduler finds a unit of
concurrency, takes a warm instance or creates one, runs the handler, and
writes a `REPORT` log line. Synchronous calls answer the caller;
asynchronous calls go through the async invoker; `create-order` sends a
message to the payments queue, whose poller invokes `charge` with batches;
the checkout runs as a workflow whose steps are function invocations.
Functions that read or write the database go through the connection proxy.

The functions, with their memory size and timeout:

| function | trigger | memory | timeout | what it does |
|---|---|---|---|---|
| `get-product` | `GET /api/products/{id}` | 512 MB | 3 s | one read from the database |
| `create-order` | `POST /api/orders` | 512 MB | 3 s | validate, store, queue the payment (idempotent on `orderId`) |
| `charge` | payments queue, workflow step | 256 MB | 6 s | charge the card exactly once |
| `refund` | checkout workflow, compensation | 256 MB | 6 s | pay back what this checkout charged, once, and close the order |
| `validate-order`, `reserve-stock`, `release-stock`, `notify` | checkout workflow | 256 MB | 3 s | the other workflow steps (reserve and release run once per item) |
| `report` | `POST /api/reports` (async) | 1,024 MB | 15 s | a heavy batch job, the noisy neighbour |

## How it works

![How it works, in six panels: a cold start against warm starts as timeline bars (init and handler apart); the account limit and reserved concurrency as ok against 429 bars; the async retry timeline and the four-by-four double-charge matrix; database connections with a pool per instance against a proxy; lanes moved by sticky against modulo assignment and per-key order with a hot key; the orchestrator run in parallel against one step at a time, and the fan-out bounded by maxConcurrency](docs/algorithms.png)

### Instances, warm starts and cold starts

An **instance** is one copy of a function's runtime with its module state
(connections, caches). It runs **one invocation at a time**, so the number
of instances a function needs is its concurrency, and by Little's law
concurrency is requests per second times seconds per request: 3,000
requests a second at 50 ms is 150 busy instances; the same spike with
cold starts and slow calls peaked at 820 in the load test.

For each invocation the scheduler:

1. checks limits (below) and finds a free unit of concurrency, or
   **throttles**;
2. takes the **most recently used** idle instance, a **warm start**. Using
   the newest first means that after a spike the extra instances sit
   unused and expire first, instead of every instance being touched just
   often enough to stay alive;
3. with no idle instance, creates one: a **cold start**. The **init**
   phase (start the runtime, load the code, run module-level code such as
   opening a pool) runs first, then the **handler** phase. Both count in
   the caller's latency; they are measured and logged apart (`initMs`,
   `durationMs`), and on-demand init is billed too;
4. when the handler finishes, puts the instance back on the idle stack
   and writes the `REPORT` line.

An instance idle for `idleTimeoutMs` (5 minutes in the simulation, 60 s
in the real server) is destroyed: **scale to zero**. The next request
after a quiet period is cold again. Platforms do not publish a fixed idle
timeout, and it varies; treat it as "minutes, not guaranteed".

**Provisioned concurrency** keeps P instances initialised all the time.
They are used first, never scale to zero, are replaced if one dies (a
timeout, an out-of-memory), count against the limits even when idle, and
are billed for every second they exist, busy or not.

### Concurrency limits

* The **account limit** (1,000 in the simulation, a common regional
  default that can usually be raised) caps all concurrent executions.
* A function with **reserved concurrency** R gets exactly R units: it can
  never run more (a **cap**, which protects a downstream system) and the
  other functions can never take them (a **guarantee**). Functions without
  a reservation share the rest, and the platform refuses a reservation
  that would leave less than a minimum unreserved (100 by default here).
  `reserved: 0` stops a function.
* A **scaling rate** limit (`scale.perWindow` new instances per window)
  models the fact that platforms cap how fast one function can add
  instances.

No free unit means a **throttle** with a reason (`function`, `account` or
`burst`): nothing runs, nothing is billed. The gateway answers **429**
with `Retry-After`. An asynchronous event that is throttled is not
dropped; it waits and is tried again later.

### Timeouts, memory and CPU

* The **timeout** kills the handler and discards the instance (the next
  request on it would be cold). Anything the handler already did stays
  done: if it charged the card and then timed out, the card was charged
  and the caller saw a failure. This is the root of the worst duplicate
  in worked example 3.
* The **memory** setting is a hard limit on runtime footprint, plus what
  the invocation allocates, plus anything leaked by earlier invocations on
  the same warm instance. Over it, the instance is killed (`oom`). A
  module-level cache that grows on every warm call is a classic slow leak.
* **Memory buys CPU.** Below `FULL_VCPU_MB` (1,769 MB, about one vCPU in
  the model AWS Lambda documents) the CPU part of the work runs
  proportionally slower. For a function that waits on I/O, 128 MB is the
  cheapest; for CPU-heavy work, duration falls almost in step with the
  price, so cost stays flat until one full vCPU, and above it a
  single-threaded function pays more for no speed:

| memory | API function: ms | $ per million | CPU-heavy function: ms | $ per million |
|---|---|---|---|---|
| 128 MB | 142.38 | 0.4979 | 5548.13 | 11.7604 |
| 512 MB | 49.1 | 0.6167 | 1402.03 | 11.8917 |
| 1,769 MB | 27 | 0.9774 | 420 | 12.2928 |
| 3,008 MB | 27 | 1.5219 | 420 | 20.7625 |

### Asynchronous invocation, retries and dead letters

`X-Invocation-Type: Event` (or an internal event) puts the event on the
invoker's queue and answers **202** at once. The invoker then runs it:

* **Failures** (an error, a timeout, out of memory) are retried **twice**,
  1 minute and then 2 minutes after the failure, so three attempts in all.
  After the last one, the event goes to the **DLQ** with reason
  `RetriesExhausted`, the attempt count, its age and the last error.
* **Throttles are not attempts.** A throttled event waits with backoff
  (exponential, equal jitter, 1 s up to 5 minutes) and is tried again.
* An event older than the **maximum event age** (6 hours by default) is
  dead-lettered with reason `MaxEventAgeExceeded`, whatever the attempt
  count. A function stuck at `reserved: 0` dead-letters everything once
  its events age out.

### At least once, and charging exactly once

Every trigger here delivers **at least once**. Duplicates come from four
places, and each breaks different handler designs:

1. **The client retried** the request (a lost response, a double click).
2. **Two deliveries at once** (a redelivery while the first is still
   running).
3. **A timeout after the side effect.** The card was charged, then the
   handler timed out before it recorded that; the retry runs again.
4. **A visibility timeout shorter than the function.** The queue thinks
   the consumer died and delivers again while it is still working.

The handler (`chargeOne`) in four modes:

| mode | what it does | survives |
|---|---|---|
| `naive` | charge on every delivery | nothing |
| `eventual` | read "already charged?" from an eventually consistent replica, then charge (check, then act) | sequential repeats only |
| `store` | claim the order id with a **conditional write** (put if absent: `IN_PROGRESS` with a lease), charge, store the result; a later delivery gets the stored result, a concurrent one is told to retry | 1, 2, 4 |
| `store+key` | `store`, plus the order id as the card provider's **idempotency key** | all four |

Only the last survives cause 3: the first delivery charged the card and
died, so its claim stayed `IN_PROGRESS` until the lease ran out, and the
retry charged again. With the key, the provider recognises the second
call and returns the first charge. The rule: **the idempotency key must
reach the system that has the side effect**, not stop at your own table.

### Paying back, exactly once

The other direction has the same problem. When a checkout fails after the
card was charged, the `refund` step (`refundOne`) must give the money back,
and it too can time out after it worked and be run again. Four rules make
that safe:

1. **Refund whenever a charge was tried, not only when it succeeded.** A
   charge step that failed on a timeout may have charged the card. The
   workflow cannot know, so it asks: the refund looks at the provider's
   own list of charges for the order and pays back what is there, which
   may be nothing.
2. **The refund has an idempotency key of its own**
   (`refund:<order>:<execution>`). The second try gets the first answer
   back, and the money moves once.
3. **Close the order first, then pay back.** The step writes `CLOSED` over
   the order's record in the idempotency store before it calls the
   provider, and the provider refuses later charges of that order too.
   Without this a new delivery would find the old result, "charged", and
   ship the goods for money that has gone back; or a charge that was still
   on its way would arrive after the refund and stay. In the opposite
   order, a crash between the two writes would leave exactly that first
   gap. The price is that a refunded order id cannot be used again: buying
   once more needs a new one, and a queue message for a closed order is
   deleted, not retried (an error would send the whole batch round again
   and take its good neighbours to the DLQ).
4. **Take back only your own charge.** Each charge carries the id of the
   execution that made it (payment APIs call this metadata). An order that
   was also paid through the payments queue keeps that payment, and stays
   open.

`POST /api/checkout` also starts **one execution per order**: a client that
lost the answer and asks again gets the execution that is there. Without
that, the second run would find the card already charged, and if its
`notify` failed it would undo the first run's finished order.

If the refund itself fails five times over about 15 seconds, the stock is still
released and the execution ends in the state `RefundOwed`, which pages a
person (`workflow_failures_total{state="RefundOwed"}`). A real shop would
keep trying for days from a queue before it asks anyone.

One choice here is worth arguing about: a checkout whose `notify` fails is
cancelled and refunded. That keeps the promise simple (a `FAILED` checkout
costs the customer nothing), but it loses a sale to a mail server. The
common alternative is to let the order stand and send the notice from a
queue with its own retries.

### Queues, partitions, lanes and ordering

The running app's payments queue has **4 partitions** (shards) and is
unordered; the load test uses a queue of 8 partitions, with and without
ordered lanes. A message's key (the order id in the app, the customer in
the load test) picks its partition by hash. The **event source mapping**
polls the queue, invokes `charge` with batches of 10, deletes the records
that succeeded and leaves the failed ones (a **partial batch failure**)
to be delivered again. A received message is invisible for the **visibility
timeout**; if it is not deleted by then, it is delivered again. After
`maxReceives` deliveries it goes to the queue's DLQ.

The visibility timeout of the payments queue is **36 s, six times the 6 s
timeout of `charge`**, the usual guideline: it leaves room for a batch that
is throttled and tried again before the queue takes it for lost.
[src/app.js](src/app.js) computes it from the function's own timeout, so
raising one cannot leave the other behind.

The queue's **age of the oldest message** counts a message until it is
deleted or dead-lettered: ready, in flight, or waiting for its retry. A
queue on which everything fails has no ready messages most of the time; an
age that looked only at those would read 0 while the money waits.

* **Unordered** (a standard queue): any poller takes any visible message,
  so many batches of one key run at once and a later update can finish
  before an earlier one.
* **Ordered**: one batch per **lane** at a time, always from the head. A
  failed batch blocks its lane and is retried (head-of-line blocking).
  Each partition is split into `lanesPerPartition` lanes by a second hash
  of the key (the idea of a "parallelization factor" on a stream shard),
  so one key always lands in one lane and keeps its order, while the
  partition gets several consumers.

Each lane is owned by one consumer. When consumers are added or removed,
`assignLanes` rebalances. **Sticky** assignment keeps every consumer at
`floor(L / n)` or one more lane and moves only lanes whose owner has more
than its share or is gone, which is the least possible. **Modulo**
(`lane % n`) often moves far more (24 of 32 lanes from 8 to 10 consumers,
where 6 are enough), and every moved lane is a pause and a chance of a
duplicate.

A throttled poll returns its batch to the queue and **counts as a
receive**, as on real queues; so a consumer starved of concurrency can
dead-letter perfectly good messages when `maxReceives` is low
(`bug_low_max_receives_dead_letters_throttled_messages`). Reserve
concurrency for the consumer, or keep `maxReceives` high.

### Database connections

A database accepts a fixed number of connections (100 here). The usual
server habit, a **pool of 10 per process** opened at start-up, becomes
one pool per **instance** when every instance is a process: 438 instances
want 4,380 connections. Worse, idle instances keep their pool open until
they scale to zero, holding connections that serve nobody. An instance
whose init cannot connect fails, and the next request creates yet another
instance that also fails.

A **connection proxy** (`ConnectionProxy`) opens connections as they are
needed, up to a fixed number below the database's limit (20 in the
running app, 80 in worked example 4), and lends one per invocation for
the whole invocation. Borrowers wait in order when
all are busy, and give up after a timeout; the proxy never opens more
than its limit. The cost is a wait in the queue at peak instead of an
error, and it shows in p99.

### The orchestrator

A checkout is four steps, one of them a fan-out over the items. Written
as one function that calls the others and waits, the waiting function is
billed for every millisecond it waits, and the steps run one at a time.
The **orchestrator** ([src/orchestrator.js](src/orchestrator.js), in the
style of AWS Step Functions or Durable Functions) runs a state machine:
`task` states invoke a function, a `map` state invokes one per item in
parallel up to `maxConcurrency`, `retry` and `retryOn` retry named errors
with backoff, `catch` moves to a compensation state, `fail` and
`succeed` end it. The checkout undoes its steps last one first: a failed
reservation goes to `Release`; a failed `Charge` or `Notify` goes to
`Refund` and then to `Release`. A map that fails waits for the items still running
before it moves to the catch, so the release step never races a
reservation that is still in flight
(`bug_compensation_races_running_reservation`). Every state entered and
every map item is a **transition**, which is how standard workflows are
billed; the history of every execution is kept and served at
`GET /api/checkout/{id}`.

### Cost

On demand, a function costs `requests x price per request` plus
`billed seconds x memory in GB x price per GB-second`, plus the gateway
per request. Provisioned concurrency adds `GB x seconds configured`
whether used or not. An always-on fleet costs `containers x (vCPU-hours +
GB-hours)` plus a load balancer, with containers sized for the peak at
60% CPU and never fewer than 2. Prices in [src/cost.js](src/cost.js) are
**illustrative**, modelled on published list prices at the time of
writing ($0.20 per million requests, $0.0000166667 per GB-second, $1 per
million gateway requests, $0.025 per 1,000 workflow transitions, $0.04048
per vCPU-hour and $0.004445 per GB-hour for containers). Check your
provider's current pricing before using any number for a decision.

## Worked examples

Each example runs on the virtual clock from
[scripts/scenarios.js](scripts/scenarios.js), and its output is the golden
file named in the heading. `make run-all` prints them all; the text below
is that real output. Two more golden files feed later sections:
[cost.json](tests/regression/golden/cost.json) (back-of-the-envelope) and
[capacity.json](tests/regression/golden/capacity.json) (capacity
planning).

### 1. Cold starts, warm starts, scale to zero (`cold_start.json`)

Requests to `get-product` (512 MB, 180 to 340 ms init) over six minutes:

```text
       0 ms  first request          get-product#1   COLD init 280.33 ms + handler 36.76 ms -> 317.09 ms
    1000 ms  one second later       get-product#1   warm handler 99.47 ms -> 99.47 ms
    2000 ms  burst of 5 at once     get-product#1   warm handler 41.74 ms -> 41.74 ms
    2000 ms  burst of 5 at once     get-product#2   COLD init 295.32 ms + handler 37.84 ms -> 333.16 ms
    2000 ms  burst of 5 at once     get-product#3   COLD init 248.13 ms + handler 38.88 ms -> 287.01 ms
    2000 ms  burst of 5 at once     get-product#4   COLD init 339.17 ms + handler 35.47 ms -> 374.64 ms
    2000 ms  burst of 5 at once     get-product#5   COLD init 252.84 ms + handler 38.37 ms -> 291.21 ms
   10000 ms  after the burst        get-product#4   warm handler 48.53 ms -> 48.53 ms
  362000 ms  after 6 quiet minutes  get-product#6   COLD init 210.54 ms + handler 35.64 ms -> 246.18 ms
  9 invocations, 6 cold, 5 instances scaled to zero; billed 416 ms of handler and 1630 ms of init
```

* A cold start costs about seven times a warm call here; init is billed
  too (1,630 ms of init against 416 ms of handler in this sparse run).
* A burst of five needs five instances: one warm, four cold. One instance
  never serves two requests at once.
* After 6 quiet minutes every instance has scaled to zero, and the next
  request is cold again. (The warm call at 1,000 ms took 99.47 ms because
  its I/O drew a slow sample; durations are random with a seed.)

The `REPORT` line of the first request:

```json
{"ts":"2026-12-18T09:00:00.317Z","level":"info","msg":"REPORT","service":"faas","requestId":"req-000001","function":"get-product","instanceId":"get-product#1","provisioned":false,"coldStart":true,"initMs":280.33,"initBilledMs":281,"durationMs":36.76,"billedMs":37,"waitMs":0,"memoryMb":512,"maxMemoryUsedMb":90,"outcome":"ok","source":"sync","attempt":1,"latencyMs":317.09}
```

Two more runs in the same file:

```text
provisioned 2, burst of 5: 2 served by provisioned instances, 3 cold starts; 10 GB-s billed for keeping them ready
leaky cache (+6 MB per warm call, 256 MB limit): memory 116, 146, 176, 206, 236 MB ..., OOM at call 25, the next call is cold: true
```

Provisioned concurrency removes exactly as many cold starts as it
provisions. The leaky function's memory is sampled every fifth call: it
grows 6 MB a call on one warm instance until call 25 is killed out of
memory and the next call starts a fresh instance.

### 2. Concurrency limits and throttling (`concurrency.json`)

An account limit of 100 (small, so the numbers are easy to read):

```text
  150 API requests at once, account limit 100                            api: 100 ok, 429 50 account
  same, API reserved 30 (a cap)                                          api: 30 ok, 429 120 function
  batch job takes 100, then 20 API requests                              api: 0 ok, 429 20 account; batch: 100 ok, 429 none
  same, API reserved 30 (a guarantee)                                    api: 20 ok, 429 none; batch: 70 ok, 429 30 account
  scaling rate 20 new instances a second, 50 at once, again 1.5 s later  api: 20 ok, 429 30 burst; apiLater: 40 ok, 429 10 burst
  300 batch events invoked asynchronously, account limit 100             async: 300 of 300 done by 16.51 s after 643 throttled tries, 0 errors
  set api reserved 90: refused (reserved 90 leaves less than 20 unreserved (account limit 100, already reserved 0))
  set api reserved 30 provisioned 40: refused (provisioned cannot exceed reserved)
  set api reserved 50: accepted
  set batch reserved 40: refused (reserved 40 leaves less than 20 unreserved (account limit 100, already reserved 50))
```

* A reservation is both a **cap** (row 2: the API itself is throttled at
  30) and a **guarantee** (row 4: the batch job cannot take the API's 30,
  so the API answers all 20).
* The scaling rate allows 20 new instances a second: 1.5 s later the 20
  warm instances plus 20 new ones serve 40.
* Asynchronous events are never lost to throttles: 300 events through 100
  units finish in 16.51 s after 643 throttled tries, none of which counted
  as an attempt.

### 3. Async retries, dead letters and double charges (`async.json`)

```text
  always failing: attempt 1 at 0.16 s error, attempt 2 at 60.18 s error, attempt 3 at 180.19 s error -> DLQ RetriesExhausted after 3 attempts
  reserved 0, max event age 120 s: 80 throttled tries, DLQ {"MaxEventAgeExceeded":10}
  90 s outage of a dependency, 120 events: 120 succeeded, attempts needed {"1":30,"2":60,"3":30}, DLQ 0
```

The retries (1 minute, then 2) carry 120 events through a 90 s outage
with nothing dead-lettered; the 30 events that arrived early in the
outage needed all three attempts.

Then 20 orders, each delivered twice by one of the four causes, against
the four handler designs:

```text
  client retried the request                     naive     40 deliveries -> 40 charges for 20 orders  DOUBLE CHARGED x20
  client retried the request                     eventual  40 deliveries -> 20 charges for 20 orders
  client retried the request                     store     40 deliveries -> 20 charges for 20 orders
  client retried the request                     store+key 40 deliveries -> 20 charges for 20 orders
  two deliveries at once                         naive     40 deliveries -> 40 charges for 20 orders  DOUBLE CHARGED x20
  two deliveries at once                         eventual  40 deliveries -> 40 charges for 20 orders  DOUBLE CHARGED x20
  two deliveries at once                         store     60 deliveries -> 20 charges for 20 orders
  two deliveries at once                         store+key 60 deliveries -> 20 charges for 20 orders
  timeout after the charge, then a retry         naive     40 deliveries -> 40 charges for 20 orders  DOUBLE CHARGED x20
  timeout after the charge, then a retry         eventual  40 deliveries -> 40 charges for 20 orders  DOUBLE CHARGED x20
  timeout after the charge, then a retry         store     40 deliveries -> 40 charges for 20 orders  DOUBLE CHARGED x20
  timeout after the charge, then a retry         store+key 40 deliveries -> 20 charges for 20 orders
  visibility timeout shorter than the function   naive     29 deliveries -> 29 charges for 20 orders  DOUBLE CHARGED x9
  visibility timeout shorter than the function   eventual  29 deliveries -> 29 charges for 20 orders  DOUBLE CHARGED x9
  visibility timeout shorter than the function   store     29 deliveries -> 20 charges for 20 orders
  visibility timeout shorter than the function   store+key 29 deliveries -> 20 charges for 20 orders
```

* `eventual` looks right in a sequential test and fails under
  concurrency: both deliveries read "not charged" from the replica.
* `store` turns the concurrent duplicate into a retry (60 deliveries: the
  second delivery is told "in progress, try later" and comes back to find
  the stored result) but cannot see a charge that happened before a
  timeout.
* Only `store+key` is clean in every row.

### 4. Database connections (`connections.json`)

`get-product` at 1,500 requests a second for 10 s against a database
with 100 connections (25 ms to open one):

```text
  direct, pool of 10 per instance    errors 86.79% ({"TooManyConnections":13019}), db peak 100 of 100, held by idle instances 100, instances created 13,029, p50 45.93 ms, p99 96.66 ms
  direct, pool of 1 per instance     errors 2.49% ({"TooManyConnections":374}), db peak 100 of 100, held by idle instances 100, instances created 474, p50 46.1 ms, p99 99.95 ms
  proxy, 80 connections              errors 0% ({}), db peak 80 of 100, held by idle instances 0, instances created 436, p50 52.45 ms, p99 429.58 ms
```

* A pool of 10 per instance fills the database with the first 10
  instances; every later init fails, and each failure creates another
  instance (13,029 created for 15,001 requests).
* A pool of 1 is better but still fails 2.49%, and after the load all 100
  connections are held by idle instances that serve nobody.
* The proxy never asks for more than 80. 4,499 invocations waited for a
  connection (at most 198.16 ms). The p99 of 429.58 ms is a cold start
  that also waited (without the waits the p99 would be about 334 ms): a
  slower tail instead of errors.

### 5. Fan-out with an orchestrator (`orchestration.json`)

A checkout of 8 items, warm (a warm-up execution runs first):

```text
  parallel map (step functions style)              414.19 ms, 11 invocations, 12 transitions, 0 GB-s spent waiting, $305.2 per million checkouts (300 of it transitions)
  one step at a time, a function waiting on each   813.37 ms, 12 invocations, 0 transitions, 0.41 GB-s spent waiting, $12.57 per million checkouts (0 of it transitions)
  sold-out item: FAILED, StateEntered Validate +0 ms > StateEntered Reserve +316.38 ms > MapFailed Reserve +678.46 ms > CatchTaken Reserve +678.46 ms > StateEntered Release +678.46 ms > StateEntered Failed +997.21 ms > ExecutionFailed +997.21 ms; stock 1000 -> 1000, charged 0
  card network down 1.5 s: SUCCEEDED after 1 retry, charged 1
  notify never works:                                    FAILED, last state Failed, after 3.65 s; charged 1 (10053 cents), refunded 1 (10053 cents) in 1 try, stock 1000
  every charge times out (after the card was charged):   FAILED, last state Failed, after 11.44 s; charged 1 (10053 cents), refunded 1 (10053 cents) in 1 try, stock 1000
  refund times out for 20 s (after it paid back):        FAILED, last state Failed, after 29.30 s; charged 1 (10053 cents), refunded 1 (10053 cents) in 4 tries, stock 1000
  refund never works:                                    FAILED, last state RefundOwed, after 20.01 s; charged 1 (10053 cents), refunded 0 (0 cents) in 5 tries, stock 1000
  100 checkouts, map maxConcurrency 10: reserve-stock peak concurrency 800, p50 1557.09 ms, p99 1810.34 ms
  100 checkouts, map maxConcurrency 2: reserve-stock peak concurrency 200, p50 1618.49 ms, p99 1826.76 ms
```

* The parallel map halves the checkout time, and nothing is billed for
  waiting. But at $0.025 per 1,000 transitions, the 12 transitions cost
  $300 per million checkouts against $3 of compute: an orchestrator is
  worth it for reliability (history, retries, compensation), not to save
  money on short steps. Express-style workflows (billed by duration) or a
  single function exist for that reason.
* The sold-out checkout releases every reservation (stock back to 1,000)
  and charges nothing. The card outage is absorbed by one retry.
* Past the charge, a failure sends the money back before the stock. In the
  second row no charge step ever succeeded, yet the card had been charged
  on the first try, and the refund found it. In the third the refund step
  ran four times and paid back once. Only a refund that never works leaves
  the customer out of pocket, and that one ends in a state of its own.
* `maxConcurrency` is how a fan-out protects what is behind it: 100
  checkouts at once with 10 per map need 800 concurrent `reserve-stock`
  instances (800 cold starts); with 2 per map, 200, for 4% more median
  latency.

### 6. Partitions, rebalancing and per-key order (`partitions.json`)

```text
  10,000 keys on 8 partitions: [1273,1195,1244,1275,1214,1245,1324,1230] (max/mean 1.06)
  sticky  32 lanes: 8->10 moved 6 (least 6), 10->12 moved 4 (least 4), 12->16 moved 8 (least 8), 16->24 moved 8 (least 8), 24->32 moved 8 (least 8), 32->20 moved 12 (least 12)
  modulo  32 lanes: 8->10 moved 24 (least 6), 10->12 moved 22 (least 4), 12->16 moved 20 (least 8), 16->24 moved 16 (least 8), 24->32 moved 8 (least 8), 32->20 moved 12 (least 12)
  unordered  3000 events on 50 keys: 150 per-key inversions, 11 keys end stale; acct-7 applied 1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,19,20,21,18,22,23,24
  ordered    3000 events on 50 keys: 0 per-key inversions, 0 keys end stale; acct-7 applied 1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24
  hot key with 30% of events: busiest lane 32.37% (even share 3.13%)
```

* Sticky assignment always moves the least possible number of lanes;
  modulo moves four times as many going from 8 to 10 consumers.
* Unordered consumers applied update 18 of `acct-7` after 19, 20 and 21;
  11 keys ended with an older value than their last update. Ordered lanes
  apply every key in order.
* A hot key cannot be spread: one key is one lane, so 30% of the traffic
  lands on one of 32 lanes.

## Real-world examples

Kept factual and hedged: details change, so check each provider's current
documentation.

* **AWS Lambda** runs one request per execution environment, documents a
  default regional concurrency quota (1,000 in many accounts, raisable on
  request), reserved and provisioned concurrency, a 15 minute maximum
  timeout, and CPU allocated in proportion to memory (about one vCPU at
  1,769 MB). Asynchronous invocations are retried twice by default, with
  a configurable maximum event age of up to 6 hours, and failed events can
  go to a DLQ or an on-failure destination. SQS event source mappings
  support partial batch responses (`ReportBatchItemFailures`); Kinesis and
  DynamoDB stream mappings have a parallelization factor that splits a
  shard while keeping per-key order. RDS Proxy is the managed connection
  proxy, and Step Functions prices Standard workflows per state transition.
  SnapStart (for some runtimes) shortens cold starts by restoring a
  snapshot of an initialised environment.
* **Google Cloud Functions** (now part of Cloud Run functions in its
  second generation) documents minimum instances to keep some warm and
  maximum instances to cap scale-out. Unlike this lesson's model, a second
  generation instance can serve **several requests at once** (a
  configurable concurrency), which changes the instance count and the
  database connection math.
* **Azure Functions** has a Consumption plan that scales to zero, a
  Premium plan with pre-warmed (always ready) instances, and a newer Flex
  Consumption plan with always-ready instances and per-instance
  concurrency. Durable Functions provides orchestrations with fan-out and
  fan-in, replay-based history, and retries.
* **Cloudflare Workers** run code in V8 isolates inside an existing
  process rather than a container or micro-VM per instance, so a start
  takes milliseconds rather than hundreds of milliseconds, and its
  standard pricing counts CPU time rather than wall-clock duration. The
  trade is a restricted runtime (no arbitrary native binaries, limits on
  CPU time per request).
* Payment APIs such as Stripe's accept an `Idempotency-Key` header, which
  is the provider-side key that worked example 3 shows is needed.

## Trade-offs

| You gain | You pay |
|---|---|
| No idle bill: scale to zero (525 instances destroyed in the quiet gap of the load test) | Cold starts: 0.85% of requests, and they are the tail (cold p50 305 ms against warm p99 93 ms) |
| Scale-out in seconds without capacity planning (200 to 3,000 requests a second with 0 throttles) | Concurrency limits shared by the whole account; one batch job can throttle 61.64% of your API |
| Pay per request: $0.43 a month at 0.1 requests a second | Pay per request: 2.6 times a fleet's bill at 1,000 requests a second |
| Retries, DLQs and triggers built into the platform | At-least-once everywhere: every handler must be idempotent, with the key reaching the side effect |
| Isolation: one request per instance, a crash or a leak kills one instance | Module state is per instance: thousands of pools and caches, none shared |
| No servers to patch or scale | Platform limits (timeout, memory, payload size, connections) and vendor-specific triggers and config |
| Provisioned concurrency removes cold starts | ...and brings back an idle bill (provisioned 200 doubles the cost of the spiky load) |
| An orchestrator gives history, retries and compensation | Transitions cost more than the compute of short steps ($300 against $3 per million checkouts) |

## Back-of-the-envelope

From [cost.json](tests/regression/golden/cost.json) and
[capacity.json](tests/regression/golden/capacity.json):

* **Concurrency = rate x duration.** 4,630 requests a second at 50 ms
  plus 0.5% of 260 ms of init is 238 busy instances at a steady peak. A
  step spike needs about 4.5 times that before warm instances catch up
  (measured: 820 against 180 in the simulation), so 1,071.
* **Account limit** = (spike + queue consumers) x 1.25 headroom =
  (1,071 + 28) x 1.25 = **1,374**, more than a common default of 1,000:
  raise the quota before launch, not during the spike.
* **Cost of one API request**: 50 ms x 0.5 GB = 0.025 GB-s, about
  $0.00000042, plus $0.0000002 per request and $0.000001 at the gateway.
  The gateway is the biggest part: $1 of the $1.62 per million in the
  usage example.
* **Break-even with a fleet**: a container (1 vCPU, 2 GB) costs about
  $36.04 a month; at 9 ms of CPU per request and 60% target utilisation,
  one serves about 67 requests a second. Two containers (the minimum for
  availability) cost $88.51 a month with the load balancer, so
  serverless is cheaper below **20.69 requests a second** for the API
  function and below **9.46** for an I/O-heavy one (250 ms waiting on I/O,
  billed by serverless, almost free on a container):

| requests/s | requests a month | serverless $/month | containers | fleet $/month | cheaper |
|---|---|---|---|---|---|
| 0.1 | 0.26 M | 0.43 | 2 | 88.51 | serverless |
| 1 | 2.63 M | 4.28 | 2 | 88.51 | serverless |
| 10 | 26.28 M | 42.77 | 2 | 88.51 | serverless |
| 50 | 131.4 M | 213.85 | 3 | 124.55 | fleet |
| 100 | 262.8 M | 427.71 | 5 | 196.63 | fleet |
| 200 | 525.6 M | 855.41 | 9 | 340.79 | fleet |
| 500 | 1,314 M | 2,138.54 | 23 | 845.35 | fleet |
| 1,000 | 2,628 M | 4,277.07 | 45 | 1,638.23 | fleet |

  The fleet here is sized for its peak and runs all month; if your
  traffic is spiky, the fleet must be sized for the spike, which moves
  the break-even up (load test: 60 containers sized for the peak cost
  $3.38 per million against $1.68 on demand).
* **Provisioned concurrency** of 200 instances at 512 MB costs about
  **$1,095 a month** whether used or not: worth it when the cold-start
  tail costs more than that.
* **Database**: 70% of 238 steady instances hold a connection for their
  whole duration: **167** connections through a proxy. Direct pools of
  10 sized for the spike would want **7,500**.
* **Logs**: one `REPORT` line (380 bytes) and two application lines (220
  bytes each) per invocation, 102 million invocations a day: **83.6 GB a
  day**.

## Failure modes

* **Cold-start storm.** A spike, a deploy (every instance is new) or the
  first request after a quiet night: many requests pay init at once.
  Detected by `function_cold_starts_total` and the gap between p99 and
  p99.9 of `function_latency_seconds`. Mitigate with provisioned
  concurrency for the expected floor, a smaller package and lazy init,
  and moving heavy init (large SDK clients) out of the request path.
* **Throttling by a neighbour.** A batch job or a retry storm takes the
  whole account limit and the API answers 429. Reserve concurrency for
  latency-critical functions and cap the batch job with its own
  reservation; alert on `function_throttles_total{reason="account"}`.
* **Self-throttling.** A reservation below the real peak throttles the
  function itself (`reason="function"`, 8.81% in the load test's
  reserved-150 row). Size reservations from measured peak concurrency.
* **Double side effects.** A timeout after the charge, a visibility
  timeout shorter than the function, a client retry, a concurrent
  redelivery. Mitigate with a conditional-write idempotency store plus the
  idempotency key at the provider; set the visibility timeout to at least
  six times the function timeout (a common guideline; the running app has
  36 s for the 6 s `charge`); alert on `payments_extra_charges` above 0.
* **Money kept for an order that failed.** A step after the charge fails,
  or the charge step times out after charging. Refund as a compensation
  with its own idempotency key, close the order so that nothing can charge
  or replay it, and give a refund that will not go through a state of its
  own (`RefundOwed`) that pages a person.
* **A stuck queue that looks healthy.** Every message fails and waits for
  its retry, so none is ready. Measure the age of the oldest message not
  yet deleted, wherever it is.
* **Connection exhaustion.** Pools per instance exceed the database's
  limit; inits fail and create more instances. Use a proxy, one
  connection per instance at most, or a database with an HTTP or
  connectionless API.
* **Retry storms and poison events.** A failing dependency multiplies
  load by the retry count; a bad event is retried and then sits in a DLQ.
  Async retries back off by minutes; a failed queue batch comes back
  after a fixed delay, a throttled one after a growing backoff; watch
  `dlq_depth` and redrive after the fix.
* **Head-of-line blocking.** In ordered mode one failing batch stops its
  lane, and a hot key gets no more than one lane (the load test's hot
  customer: 37.97 s to catch up). Dead-letter a poison head after
  `maxReceives`; spread a hot key with a finer key if the business allows.
* **Memory leaks and timeouts.** State that grows across warm calls kills
  the instance out of memory; a timeout discards it. Both show as
  `function_instances_destroyed_total{reason}` and as extra cold starts.
* **Dead-lettered good messages.** A throttled poll counts as a receive,
  so a busy account plus a low `maxReceives` dead-letters messages that
  never ran.
* **Lost capacity on scale to zero.** On-demand instances go away after
  the idle timeout; only provisioned instances survive a quiet period, and
  the first request after it is cold.
* **Runaway cost.** A recursive trigger (a function writing to the queue
  that triggers it), an infinite retry, or a sudden traffic increase is
  billed per request with no ceiling. Set reserved concurrency as a cap
  and billing alarms.

## Going deeper: running it at scale

![Running it at scale: the spiky load over 12 minutes (requests a second, live instances and cold starts per 5 s bucket), the results of the seven API configurations from the virtual-clock load test, monthly cost against requests a second on log scales with the break-even at 20.69 requests a second, and the capacity plan at 1x, 10x and 100x with the memory tuning table](docs/scaling.png)

*Every number in this image is read from [load_test.json](tests/regression/golden/load_test.json), [cost.json](tests/regression/golden/cost.json) and [capacity.json](tests/regression/golden/capacity.json).*

### 1. Scaling and partitioning

* **The unit of scale is one concurrent execution.** Plan with Little's
  law, then add the spike factor: 820 instances at the peak of a 3,000
  requests a second spike that needs about 180 once the instances are
  warm. Every instance counts against the account limit, so the limit is
  a capacity plan, not a formality (see [auto-scaling](../../scalability/auto-scaling/)
  for the same question with servers).
* **Partition the limit.** Give latency-critical functions a reservation
  (a guarantee) and give batch work a reservation too (a cap). The
  unreserved pool is what everything else shares.
* **Shape traffic before it reaches the platform.** Rate limit at the
  gateway (see [rate-limiting](../../rate-limiting/)) so one client cannot
  use the account limit; a 429 with `Retry-After` from your gateway is
  cheaper than one from the platform after a cold start.
* **Partition queues for the slowest consumer, and lanes for order.** 8
  partitions with 1 consumer each cannot keep up with 2,000 messages a
  second (p99 age 7.37 s); 4 lanes per partition can (247 ms), and per-key
  order holds in both.
* **Rebalance with sticky assignment.** Going from 8 to 32 consumers
  moved 24 lanes, the least possible.
* **Hot keys do not scale out.** A customer with 25% of the traffic holds
  one lane: 26.97% of the work on one of 32 consumers.

### 2. Consistency model

* **At least once, everywhere**: client retries, async retries, queue
  redeliveries, workflow retries. Exactly-once effects come from the
  handler: a strongly consistent conditional write (put if absent) for
  the claim, and the key passed to the system with the side effect.
* **Never check-then-act on an eventually consistent read** for a
  decision that must happen once (`eventual` mode charges twice under
  concurrency).
* **Per key, in order** only in ordered mode and only inside one key;
  across keys and in unordered mode, handlers must tolerate any order
  (version checks or commutative updates).
* **No distributed transaction.** The checkout is a saga: reserve, charge,
  and on failure refund, then release. The orchestrator holds its history.
  Between the charge and the refund the customer does see the money gone:
  a compensation repairs, it does not hide.

### 3. Failure handling

| failure | how it is detected | mitigation | test that proves it |
|---|---|---|---|
| Cold-start tail | `function_cold_starts_total`; p99.9 of `function_latency_seconds` | Provisioned concurrency for the floor, smaller init | `measures the init phase and the handler phase separately`, `serves the first N concurrent requests without a cold start ...`, load test rows on demand and provisioned 200 |
| Noisy neighbour takes the account limit | `function_throttles_total{reason="account"}` | Reserved concurrency for the API, a cap on the batch job | `reserved concurrency is also a guarantee ...`, `bug_noisy_neighbour_throttles_api_without_reservation` |
| Reservation below the peak | `function_throttles_total{reason="function"}` | Size from measured peak concurrency | `reserved concurrency is a cap for its function`, load test row reserved 150 |
| Too fast a scale-out | `function_throttles_total{reason="burst"}` | Pre-warm with provisioned concurrency, queue the work | `limits how fast one function can add instances (burst)` |
| Timeout after the side effect | `function_invocations_total{outcome="timeout"}`, `payments_extra_charges` | Idempotency store plus provider key | `bug_timeout_after_charge_charges_twice`, `bug_only_store_plus_key_survives_every_duplicate` |
| Visibility timeout shorter than the function | `queue_redeliveries_total` against `queue_messages_sent_total` | Visibility timeout well above the function timeout; idempotent handler | `bug_visibility_timeout_shorter_than_function_redelivers` |
| Concurrent duplicate deliveries | `idempotency_replays_total{kind="in_progress"}` | Conditional write with a lease | `bug_check_then_act_idempotency_charges_twice_under_concurrency`, `store: a second delivery while the first runs ...` |
| Failing dependency (async) | `async_events_total{outcome="retried"}`, `dlq_depth` | Two retries at 1 and 2 minutes, then DLQ | `retries a failing event twice, 1 then 2 minutes later, then dead-letters it ...`, `carries events through a short outage with the retries` |
| Event too old | `dlq_depth`, DLQ reason `MaxEventAgeExceeded` | Maximum event age, redrive after the fix | `dead-letters an event that gets older than the maximum event age` |
| Throttled consumer dead-letters good messages | `dlq_depth{dlq="payments.dlq"}` while the handler has no errors | Reserve the consumer, raise `maxReceives` | `bug_low_max_receives_dead_letters_throttled_messages` |
| Database connection exhaustion | `db_connections_refused_total`, `function_instances_destroyed_total{reason="init_error"}` | Connection proxy | `bug_direct_pool_per_instance_exhausts_database`, `keeps the database under its limit with 50 instances running at once` |
| Proxy saturated | `db_proxy_borrow_waits_total`, `db_proxy_borrow_timeouts_total` | More proxy connections up to the database limit, fewer concurrent callers | `bug_db_proxy_hides_connection_errors_behind_queueing`, `times out a borrower that waits too long` |
| Out-of-order updates | per-key inversions in the simulation | Ordered lanes keyed by entity | `bug_unordered_consumers_apply_stale_update`, `keeps per-key order in ordered mode even with failures and concurrency` |
| Poison head blocks a lane | `queue_oldest_message_age_seconds` rising on one queue | `maxReceives`, then DLQ | `dead-letters a poison head after maxReceives failures so the lane moves on` |
| Memory leak across warm calls | `function_invocations_total{outcome="oom"}`, destroyed `oom` | Bound module caches; memory alarm on `maxMemoryUsedMb` | `bug_memory_leak_across_warm_invocations_ooms` |
| Compensation races a running step | executions with released stock and a later reservation | Map fails only after in-flight items finish | `bug_compensation_races_running_reservation`, `compensates when one item fails ...` |
| A step after the charge fails | `payments_refunds_total`, `workflow_failures_total{state="Failed"}` | Refund, then release; one refund key per checkout | `bug_failed_checkout_keeps_the_charge`, `bug_charge_that_timed_out_is_never_refunded`, `bug_refund_retried_pays_back_twice` |
| Refund does not go through | `workflow_failures_total{state="RefundOwed"}` | Five tries, then a person | `ends in RefundOwed when the refund itself never goes through ...` |
| Refunded order charged or shipped again | a `FAILED` checkout with `PaymentClosed` in its history | Close the order in the store and at the provider before paying back | `bug_refunded_order_counts_as_paid`, `a charge that finishes late cannot reopen a closed order` |
| Refund of a payment that is not this checkout's | `payments_refunds_total` above the failed checkouts | The charge carries the execution id; one execution per order | `bug_refund_takes_back_someone_elses_payment`, `bug_checkout_posted_twice_runs_twice` |
| Every message fails and waits for a retry | `queue_oldest_message_age_seconds` | Count messages until they are deleted, not only ready ones | `bug_oldest_message_age_hides_messages_waiting_for_a_retry` |
| Provisioned capacity lost after idle | cold starts after a quiet period on a provisioned function | Provisioned instances never scale to zero | `bug_scale_to_zero_drops_provisioned_capacity`, `counts provisioned units against the limit even when idle ...` |

### 4. Observability

[src/metrics.js](src/metrics.js) is a small Prometheus text module;
[src/observability.js](src/observability.js) observes three histograms
(init, handler, latency) from every invocation report and copies the
platform, queue, database and payment counts into counters and gauges at
scrape time. Labels come from fixed sets (function, outcome, reason,
state, route, status, queue, dlq, kind), never a request or order id.

| Metric | Type | Meaning |
|---|---|---|
| `function_invocations_total{function,outcome}` | counter | `ok`, `error`, `timeout`, `oom`, `throttled` |
| `function_throttles_total{function,reason}` | counter | `function` (reserved cap), `account`, `burst` |
| `function_cold_starts_total{function}` | counter | Invocations that ran an init phase |
| `function_instances{function,state}`, `function_instances_destroyed_total{function,reason}` | gauge, counter | `init`, `idle`, `busy`; destroyed `idle` (scale to zero), `timeout`, `oom`, `init_error`, `retired` |
| `function_concurrent_executions{function}`, `account_concurrent_executions`, `account_concurrency_limit` | gauge | Concurrency in use and the limit |
| `function_reserved_concurrency{function}`, `function_provisioned_concurrency{function}` | gauge | Configuration (a function without a reservation has no reserved series; removing the reservation removes it) |
| `function_init_duration_seconds`, `function_duration_seconds`, `function_latency_seconds` | histogram | Init, handler, and arrival to answer (the cold-start tail shows in the last) |
| `function_billed_gb_seconds_total{function}` | counter | Billed GB-seconds on demand, init included (provisioned not counted) |
| `async_events_total{outcome}`, `async_queue_depth` | counter, gauge | `accepted`, `succeeded`, `retried`, `throttle_retried`, `dead_lettered` |
| `queue_messages_sent_total`, `queue_deliveries_total`, `queue_redeliveries_total`, `queue_depth`, `queue_oldest_message_age_seconds` | counter, gauge | Per queue; the age covers every message not yet deleted: ready, in flight or waiting for a retry |
| `dlq_depth{dlq}` | gauge | The async DLQ and the payments DLQ |
| `db_connections_open`, `db_connections_refused_total`, `db_proxy_borrow_waits_total`, `db_proxy_borrow_timeouts_total` | gauge, counter | The database and the proxy |
| `payments_charges_total`, `payments_refunds_total`, `payments_extra_charges`, `idempotency_replays_total{kind}` | counter, counter, gauge, counter | Charges, charges paid back, double charges (must be 0), duplicates absorbed |
| `workflow_executions_total{status}`, `workflow_failures_total{state}`, `workflow_transitions_total` | counter | The orchestrator, the state in which failed executions ended, and its billing unit |
| `http_requests_total{route,status}`, `http_request_duration_seconds{route}` | counter, histogram | The gateway |

A real scrape after the curl session in How to run (lines picked): one
cold start, three successful calls and two throttles while the
reservation was 1:

```text
function_cold_starts_total{function="get-product"} 1
function_invocations_total{function="get-product",outcome="ok"} 3
function_invocations_total{function="get-product",outcome="throttled"} 2
function_throttles_total{function="get-product",reason="function"} 2
function_throttles_total{function="get-product",reason="account"} 0
function_throttles_total{function="get-product",reason="burst"} 0
```

Every invocation that runs writes one `REPORT` JSON line, a throttled one
a `THROTTLED` line, and every `/api/`, invocation and admin request one
`request` line, with the request id. `GET /logs/{requestId}` returns
them (real output; `LOG=1 make run` also prints every line on stdout):

```json
{"requestId":"demo-1","lines":[{"ts":"2026-12-27T08:51:20.044Z","level":"info","msg":"REPORT","service":"faas","requestId":"demo-1","function":"get-product","instanceId":"get-product#1","provisioned":false,"coldStart":true,"initMs":23.27,"initBilledMs":24,"durationMs":2.81,"billedMs":3,"waitMs":0,"memoryMb":512,"maxMemoryUsedMb":90,"outcome":"ok","source":"gateway","attempt":1,"latencyMs":26.76},{"ts":"2026-12-27T08:51:20.046Z","level":"info","msg":"request","service":"gateway","requestId":"demo-1","method":"GET","route":"api_products","status":200,"ms":29.09}]}
```

A client id in `X-Request-Id` is kept only if it is 1 to 64 safe
characters; otherwise a new one is made, so nobody can inject lines into
the logs. The steps of a workflow get ids made from the execution's:
`exec-demo-wf.Charge.1` is the first try of the charge, and
`exec-demo-wf.Reserve.0.1` the first try for the first item of the map (its
label in the history is `Reserve[0]`; brackets in an id would need escaping
in a URL and in a shell). Ids up to 128 characters can be looked up, so
the ones made from a long client id can be too. Tests that check metrics and logs: `exposes platform, queue,
database and payment metrics in Prometheus text`, `writes one REPORT line
per invocation with the request id`, `finds the log lines of a request id
and refuses an unsafe one`, and the HTTP load test, which checks that
every sampled request has its `REPORT` line and that
`payments_charges_total` equals the number of orders plus the checkout.

**SLIs and SLOs**

| SLI | PromQL | SLO |
|---|---|---|
| API latency | `histogram_quantile(0.99, sum by (le) (rate(function_latency_seconds_bucket{function="get-product"}[5m])))` | p99 under 150 ms (112.95 ms in the simulation) |
| Cold-start rate | `sum(rate(function_cold_starts_total{function="get-product"}[1h])) / sum(rate(function_invocations_total{function="get-product",outcome!="throttled"}[1h]))` | under 1% per hour (0.85%) |
| Throttles | `sum(rate(function_invocations_total{outcome="throttled",function=~"get-product\|create-order"}[5m])) / sum(rate(function_invocations_total{function=~"get-product\|create-order"}[5m]))` | under 0.1% |
| API availability | `1 - sum(rate(http_requests_total{route=~"api_.*",status=~"5..\|429"}[5m])) / sum(rate(http_requests_total{route=~"api_.*"}[5m]))` | 99.9% over 30 days |
| Payment freshness | `max(queue_oldest_message_age_seconds{queue="payments"})` | under 5 s for 99.9% of minutes |
| Charged exactly once | `max(payments_extra_charges)` | 0, always |
| Refunds owed | `increase(workflow_failures_total{state="RefundOwed"}[1h])` | 0, always |
| Dead letters | `delta(dlq_depth[1h])` | 0 outside a known incident |
| Database headroom | `max(db_connections_open) / 100` | under 80% |

**Alerts that page:** `payments_extra_charges` above 0 (someone was
charged twice); any `workflow_failures_total{state="RefundOwed"}` (someone
paid for a checkout that failed, and the refund did not go through); API throttles above 1% for 5 minutes, or any
`reason="account"` throttles on an API function (a neighbour or the limit
is too low); API p99 above 300 ms for 10 minutes; payments queue oldest
message above 60 s; `db_connections_refused_total` rising.
**Tickets:** `dlq_depth` above 0 (look, fix, redrive); cold-start rate
above 2% for a day (package size, init or traffic shape changed);
`account_concurrent_executions` above 80% of `account_concurrency_limit`
at the daily peak (ask for more before the next spike);
`db_proxy_borrow_waits_total` growing faster than traffic; billed
GB-seconds a day up more than 20% week over week.

### 5. Load test

`make load-test` runs (a) a discrete-event simulation on a virtual clock
([src/simulation.js](src/simulation.js)) that drives the real platform,
async invoker, queue, poller and handlers with a modelled workload,
compared with [load_test.json](tests/regression/golden/load_test.json),
and (b) a short real HTTP run ([scripts/http-load.js](scripts/http-load.js)).

**(a) Simulation, part 1: spiky API traffic.** 183,961 `GET` requests in
12 minutes: 200 a second, a spike of 3,000 a second for 20 s, 200 a
second, 6 quiet minutes (everything scales to zero), a second spike, then
200 a second (Poisson arrivals). `get-product` at 512 MB with a 180 to
340 ms init and about 50 ms of handler; 0.2% of calls hit a dependency
that takes 5 s more, past the 3 s timeout. Account limit 1,000. In the
noisy rows a `report` job (1,024 MB, about 2.7 s each) is invoked
asynchronously at 600 a second in two 60 s windows that cover the spikes.
The fleets are 1 vCPU containers that shed a request queued more than 3 s.
Latency percentiles are over successful requests. Same seed, same
numbers on every machine:

| config | ok % | 429 % | error % | throttles by reason | cold starts | cold % | p50 ms | p95 ms | p99 ms | p99.9 ms | cold p50 ms | peak conc. | scaled to zero | cost $ | $ per M |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| on demand | 99.8 | 0 | 0.2 | 0 | 1560 | 0.85 | 46.23 | 76.61 | 112.95 | 369.48 | 305.17 | 820 | 525 | 0.3093 | 1.68 |
| provisioned 200 | 99.8 | 0 | 0.2 | 0 | 50 | 0.03 | 46.1 | 74.71 | 92.81 | 121.31 | 310.04 | 212 | 41 | 0.5831 | 3.17 |
| reserved 150 (a cap) | 91.01 | 8.81 | 0.18 | function 16208 | 500 | 0.27 | 46.16 | 75.26 | 96.11 | 341.78 | 312.11 | 150 | 72 | 0.2962 | 1.61 |
| noisy neighbour, no reservation | 38.29 | 61.64 | 0.07 | account 113388 | 199 | 0.11 | 46.15 | 75.15 | 96.05 | 329.56 | 302.72 | 77 | 24 | 0.231 | 1.26 |
| noisy neighbour, API reserved 500 | 99.5 | 0.3 | 0.2 | function 545 | 1025 | 0.56 | 46.16 | 75.82 | 101.41 | 360.72 | 308.4 | 500 | 312 | 0.3078 | 1.67 |
| fleet of 6 containers (base load) | 37.54 | 0 | 62.46 | - | 0 | 0 | 25.96 | 1513.11 | 2719.17 | 2970.57 | 0 | - | 0 | 0.0664 | 0.36 |
| fleet of 60 containers (peak) | 99.8 | 0 | 0.2 | - | 0 | 0 | 24.86 | 43.94 | 56.82 | 76.19 | 0 | - | 0 | 0.6218 | 3.38 |

Reading it:

* **On demand** absorbs both 15x spikes with no throttles. The 0.85% of
  requests that were cold are the tail: cold p50 305 ms against a warm
  p99 of 92.53 ms, which is why p99.9 (369 ms) is three times p99. The
  0.2% errors are the slow dependency, cut at the 3 s timeout (371
  instances discarded and replaced).
* **Provisioned 200** removes 97% of cold starts and cuts p99.9 to
  121 ms, at almost twice the cost for this spiky load (the 200 instances
  are billed through the 6 quiet minutes).
* **Reserved 150** is a cap below the spike's 820: 8.81% throttled.
* The **noisy neighbour** takes the whole account limit in the spike
  windows: without a reservation the API loses 61.64% of its requests to
  429s. With 500 reserved for the API, 0.3% (the spike needs 820, so a
  few still hit the cap). The batch job then has 500 units and finishes
  later (64,702 of 71,963 events done by the end of the run, none
  dead-lettered).
* A **fleet sized for the base load** (6 containers) is cheap and melts
  in the spikes: 62.46% shed after queueing for 3 s, p99 2.7 s. A **fleet
  sized for the peak** (60) has the best latency (no cold starts, p99
  56.82 ms) and costs twice as much as on demand for this traffic,
  because it idles through the quiet minutes.

**(a) part 2: queue consumers.** 2,000 payment messages a second for 60 s
into 8 partitions, keyed by 20,000 customers (Zipf 1.0), consumed in
batches of 10 at 1,769 MB; 2% of batches fail once (a downstream blip,
retried after 200 ms):

| config | peak conc. | age p50 ms | age p99 ms | max depth | catch-up s | per-key inversions | keys left stale | redeliveries | DLQ | busiest lane % |
|---|---|---|---|---|---|---|---|---|---|---|
| unordered, 32 concurrent batches | 32 | 21.57 | 225.79 | 481 | 0.16 | 1125 | 9 | 2481 | 0 | - |
| ordered, 8 partitions x 1 lane | 8 | 134.53 | 7367.3 | 4434 | 8.12 | 0 | 0 | 2488 | 0 | 18.81 (even 12.5) |
| ordered, 8 partitions x 4 lanes | 32 | 34.35 | 247.32 | 483 | 0.09 | 0 | 0 | 2404 | 0 | 11.25 (even 3.13) |
| ordered 8 x 4, consumers 8 -> 32 at 20 s | 31 | 42.09 | 10103.34 | 4330 | 0.23 | 0 | 0 | 2527 | 0 | 11.25 (even 3.13) |
| ordered 8 x 4, one customer is 25% of traffic | 32 | 39.01 | 36277.8 | 12864 | 37.97 | 0 | 0 | 2567 | 0 | 26.97 (even 3.13) |

* **Unordered** is fast and wrong for last-write-wins updates: 1,125
  records applied after a newer one of the same key, and 9 customers end
  with an older value.
* **One lane per partition** keeps order but runs only 8 batches at once
  and falls 7.37 s behind at p99. **Four lanes** keep order with 32
  batches at once and a p99 of 247 ms.
* **Starting with 8 consumers** builds a backlog for 20 s (p99 10.1 s);
  the rebalance to 32 moves 24 lanes (the least possible), the backlog
  is gone about 22 s later, and the last message is done 0.23 s after the
  producers stop.
* **One hot customer** with 25% of the traffic is 26.97% of the work on
  one lane, which cannot go faster than one consumer: it finishes 37.97 s
  after the producers stop.

**(b) Real HTTP** on 127.0.0.1, port 0: the whole platform in one process
on real timers (short init and handler times, 60 s idle timeout). 16
concurrent clients send 3,000 requests: 70% `GET /api/products/{id}`,
30% `POST /api/orders`, 10% of the orders sent twice. Then a burst of 12
`POST /functions/notify/invocations` with `notify` reserved at 2 and 1 s
of injected latency, and one checkout workflow. It checks correctness
only: every status, every repeated order answered once with `201` and
once with `200`, the payments queue drained
with an empty DLQ, every sampled order charged exactly once, a `REPORT`
line for every sampled request id, 429 with `Retry-After` in the burst,
the checkout `SUCCEEDED`, and `/metrics` adding up. One sample run
(numbers depend on the machine):

| clients | requests | req/s | GET p50 ms | GET p95 ms | GET p99 ms | POST p50 ms | POST p99 ms | cold starts | peak instances | burst on reserved 2 |
|---|---|---|---|---|---|---|---|---|---|---|
| 16 | 3082 | 1643 | 8.49 | 18.3 | 25.63 | 8.27 | 37.51 | 24 | 16 | 2 ok, 10 x 429 |

That run ended with: 884 orders (82 `POST`ed twice) charged exactly once
each, 164 duplicate deliveries absorbed. Run ten times in a row on a
shared 4-core machine, every run passed, with 1,545 to 2,046 requests a
second and a `GET` p99 of 22.76 to 35.43 ms.

### 6. Capacity planning

From [src/capacity.js](src/capacity.js) (`capacity.json`; assumptions in
the file, several measured in the simulation). 1x is 100 million API
requests a day (peak 4 times the average) and 2 million queued payments:

| | 1x | 10x | 100x |
|---|---|---|---|
| API requests a day | 100 million | 1 billion | 10 billion |
| Average / peak requests a second | 1,157 / 4,630 | 11,574 / 46,296 | 115,741 / 462,963 |
| Steady concurrency at peak | 238 | 2,375 | 23,750 |
| Spike concurrency (x4.5) | 1,071 | 10,688 | 106,875 |
| Charge consumers at peak | 28 | 278 | 2,778 |
| Account limit needed (x1.25 headroom) | 1,374 | 13,708 | 137,067 |
| Database connections via proxy | 167 | 1,663 | 16,625 |
| Database connections, direct pools of 10 | 7,500 | 74,820 | 748,130 |
| Cold starts a day (0.5%) | 500,000 | 5 million | 50 million |
| Billed GB-seconds a month | 82.58 M | 825.81 M | 8,258 M |
| Logs a day | 83.6 GB | 836.4 GB | 8,364 GB |
| Serverless $/month (compute + gateway) | 1,997 + 3,042 = 5,039 | 19,969 + 30,417 = 50,385 | 199,686 + 304,167 = 503,852 |
| Always-on fleet (containers, $/month) | 70, 2,539 | 695, 25,064 | 6,945, 250,315 |

The fleet column includes a load balancer's fixed price but no gateway:
compare it with the compute part of the serverless bill plus whatever
gateway you would run in front of the fleet.

**What changes at 10x and 100x**

At **10x** (46,000 requests a second at peak):

* **The account limit is the plan.** 13,708 concurrent executions is far
  above any default quota; ask for it weeks ahead, and split workloads
  over accounts or regions so one account's limit is not the whole
  product's.
* **Cold starts stop being rare events.** 5 million a day: provisioned
  concurrency for the daily floor (a schedule that follows the traffic
  curve), and a ruthless look at init time (package size, lazy clients).
* **The gateway dominates the bill** ($30,417 of $50,385). At this volume
  a cheaper front door (an HTTP API tier, a load balancer in front of
  functions, or containers for the hottest route) is the first saving.
* **The database proxy becomes a fleet.** 1,663 connections is past what
  one relational primary serves comfortably: read replicas behind the
  proxy, caching of product reads (see
  [caching](../../caching/)), and moving hot reads to a store with an
  HTTP API.
* **Logs cost real money.** 836 GB a day: sample `REPORT` lines of
  successful warm calls, keep every cold start, error and throttle.
* **Look at containers for the steady part.** The fleet is half the
  price; a common split is containers for the base load and functions for
  the spikes and the event-driven edges.

At **100x** (463,000 requests a second at peak):

* **Steady high traffic is not serverless territory on cost.** $503,852
  a month against $250,315 for a fleet plus its load balancers; at this
  size the always-on base belongs on containers or servers, and
  serverless keeps the spiky, rare and event-driven work.
* **Multi-region by default.** 137,067 concurrent executions and 10
  billion requests a day go through several regions and several
  accounts, with traffic routed by region (see
  [multi-region active-active](../multi-region-active-active/)).
* **Idempotency stores and queues are big systems.** 200 million charges
  a day in the idempotency table with a TTL longer than the longest
  redelivery window; payments queues with thousands of lanes and sticky
  assignment, because modulo rebalancing at this size moves thousands of
  lanes on every scale step.
* **Per-request pricing makes bugs expensive.** A retry storm or a
  recursive trigger at this volume costs thousands of dollars an hour:
  reserved concurrency as a hard cap on every function, and billing
  alarms that page.

## API

JSON answers carry `Cache-Control: no-store`; every answer carries
`X-Request-Id`. The server listens on `PORT` (18124
with `make run`).

| Method and path | Answer |
|---|---|
| `GET /api/products/{id}` | Runs `get-product`: `200` with the product and `X-Cold-Start`, `X-Init-Duration-Ms`, `X-Duration-Ms`, `X-Billed-Duration-Ms`, `X-Instance-Id`; `404` unknown product; `400` bad id |
| `POST /api/orders` | Body `{orderId, customerId, items: [{sku, qty}]}`; runs `create-order`: `201` with the order and `replayed: false`, then `200` with `replayed: true` for the same `orderId`; `400` with `problems` |
| `POST /api/reports` | Runs `report` asynchronously: `202 {requestId, status: "accepted"}` |
| `POST /api/checkout` | Body `{orderId, customerId, items}`; starts the workflow: `202 {executionId, status, replayed: false, links}` with `Location`; `200` with `replayed: true` and the same execution for an `orderId` whose checkout is running or has succeeded |
| `GET /api/checkout/{executionId}` | Status, input, history, output or error |
| `POST /functions/{name}/invocations` | `X-Invocation-Type: RequestResponse` (default) runs it and answers; `Event` answers `202` and runs it through the async invoker |
| `GET /functions`, `GET /functions/{name}` | Configuration, account concurrency, per-function stats |
| `PUT /functions/{name}/concurrency` | Body `{reserved, provisioned}` (`null` removes a reservation); `400` with the reason when the platform refuses |
| `PUT /functions/{name}/fault` | Body `{errorRate: 0..1, extraMs: 0..60000}`: inject failures or latency |
| `GET /queues/payments` | Depth, oldest age, per-partition counts, poller stats, DLQ size |
| `GET /dlq` | The async DLQ and the payments DLQ, by reason, with the last 20 entries |
| `GET /payments/{orderId}` | Charges and refunds for that order and the provider's totals (`doubleCharged` must be 0) |
| `GET /logs/{requestId}` | Every log line of a request id, also of one workflow step, such as `exec-demo-wf.Reserve.0.1`; `404` if there is none, `400` for an unsafe id |
| `GET /health` | Account concurrency, instances per function, async depth, queue and DLQ depths, database connections |
| `GET /metrics` | Prometheus text |

How an invocation becomes HTTP: `ok` is the handler's status (200 by
default), throttled is **429** with `Retry-After`, a timeout is **504**, a
handler error or out of memory is **502**. `PUT` endpoints need
`X-Admin-Token` (`dev-admin-token` by default, or `ADMIN_TOKEN`): `401`
without it. Environment: `PORT`, `HOST`, `ACCOUNT_LIMIT`, `DB_MODE`
(`proxy` or `direct`), `DB_MAX_CONNECTIONS`, `PROXY_CONNECTIONS`,
`CHARGE_MODE` (`naive`, `eventual`, `store`, `store+key`), `ADMIN_TOKEN`,
`LOG=1` to print every JSON log line.

## How to run

Requires Node.js 22. No `npm install`: there are no dependencies.

```bash
make test        # unit + integration + regression (about 10 s)
make run         # the platform, the functions and the gateway on http://127.0.0.1:18124
make run-all     # print every worked example, then start the server, read a product, place an order and check it was charged once
make load-test   # the virtual-clock simulation (checked against the golden file), then a real HTTP run (about 15 s)
make golden      # regenerate tests/regression/golden/*.json (only when a change is intended)
```

With `make run` in one terminal (`LOG=1 make run` to see the log lines):

```bash
B=http://127.0.0.1:18124
T='X-Admin-Token: dev-admin-token'

# A cold start, then a warm one
curl -s -i -H 'X-Request-Id: demo-1' $B/api/products/p-0042
curl -s -D - -o /dev/null $B/api/products/p-0042 | grep -i -E 'x-cold-start|x-init|x-duration'
curl -s $B/logs/demo-1

# Place an order twice: one order, one charge
curl -s -X POST -H 'content-type: application/json' \
  -d '{"orderId":"ord-demo-1","customerId":"c-1","items":[{"sku":"p-0042","qty":2}]}' $B/api/orders
curl -s -X POST -H 'content-type: application/json' \
  -d '{"orderId":"ord-demo-1","customerId":"c-1","items":[{"sku":"p-0042","qty":2}]}' $B/api/orders
sleep 1; curl -s $B/payments/ord-demo-1

# Throttle: reserve 1, slow it down, send 3 at once
curl -s -X PUT -H "$T" -d '{"reserved":1}' $B/functions/get-product/concurrency
curl -s -X PUT -H "$T" -d '{"extraMs":500}' $B/functions/get-product/fault
for i in 1 2 3; do curl -s -o /dev/null -w '%{http_code}\n' $B/api/products/p-0001 & done; wait
curl -s -X PUT -H "$T" -d '{"reserved":null}' $B/functions/get-product/concurrency
curl -s -X PUT -H "$T" -d '{"extraMs":0}' $B/functions/get-product/fault

# Asynchronous invocation and a checkout workflow
curl -s -X POST -H 'X-Invocation-Type: Event' -H 'X-Request-Id: demo-async-1' \
  -d '{"orderId":"ord-demo-1"}' $B/functions/notify/invocations
sleep 1; curl -s $B/logs/demo-async-1
curl -s -X POST -H 'content-type: application/json' -H 'X-Request-Id: demo-wf' \
  -d '{"orderId":"ord-demo-2","customerId":"c-42","items":[{"sku":"p-0001","qty":1},{"sku":"p-0002","qty":3}]}' $B/api/checkout
sleep 1; curl -s $B/api/checkout/exec-demo-wf
curl -s $B/logs/exec-demo-wf.Reserve.0.1

# A checkout that fails after the charge: notify is broken, so the card is refunded
curl -s -X PUT -H "$T" -d '{"errorRate":1}' $B/functions/notify/fault
curl -s -X POST -H 'content-type: application/json' -H 'X-Request-Id: demo-refund' \
  -d '{"orderId":"ord-demo-3","customerId":"c-42","items":[{"sku":"p-0003","qty":1}]}' $B/api/checkout
sleep 2; curl -s $B/api/checkout/exec-demo-refund
curl -s $B/payments/ord-demo-3
curl -s -X PUT -H "$T" -d '{"errorRate":0}' $B/functions/notify/fault

curl -s $B/health
curl -s $B/metrics | grep -E '^function_(cold_starts|throttles)_total'
```

Real output (real timers, so the milliseconds differ on every run; some
headers left out). The cold read, then the warm one:

```text
HTTP/1.1 200 OK
x-request-id: demo-1
x-cold-start: true
x-init-duration-ms: 23.27
x-duration-ms: 2.81
x-billed-duration-ms: 3
x-instance-id: get-product#1

{"id":"p-0042","name":"Product 42","priceCents":2054,"stock":1000}

x-cold-start: false
x-init-duration-ms: 0
x-duration-ms: 8.28
```

The order placed twice, and its payment:

```text
{"orderId":"ord-demo-1","amountCents":4108,"status":"PAYMENT_PENDING","replayed":false}
{"orderId":"ord-demo-1","amountCents":4108,"status":"PAYMENT_PENDING","replayed":true}
{"orderId":"ord-demo-1","charges":1,"refunds":0,"totals":{"calls":1,"charges":1,"keyReplays":0,"amountCents":4108,"refunds":0,"refundedCents":0,"orders":1,"doubleCharged":0,"extraCharges":0}}
```

The throttle (one instance allowed, each call held 500 ms), and a 429
with its headers:

```text
{"function":"get-product","reserved":1,"provisioned":0}
{"function":"get-product","fault":{"errorRate":0,"extraMs":500}}
429
429
200

HTTP/1.1 429 Too Many Requests
x-request-id: demo-429
content-type: application/json; charset=utf-8
cache-control: no-store
retry-after: 1

{"error":"Rate exceeded: no concurrency available","reason":"function"}
```

The asynchronous invocation and its log lines (`202` at the gateway, then
a cold `notify` with `source: "async"`):

```text
{"requestId":"demo-async-1","status":"accepted"}
{"requestId":"demo-async-1","lines":[{"ts":"2026-12-27T08:51:21.667Z","level":"info","msg":"request","service":"gateway","requestId":"demo-async-1","method":"POST","route":"invoke","status":202,"ms":0.76},{"ts":"2026-12-27T08:51:21.691Z","level":"info","msg":"REPORT","service":"faas","requestId":"demo-async-1","function":"notify","instanceId":"notify#5","provisioned":false,"coldStart":true,"initMs":16.54,"initBilledMs":17,"durationMs":8.52,"billedMs":9,"waitMs":0,"memoryMb":256,"maxMemoryUsedMb":70,"outcome":"ok","source":"async","attempt":1,"latencyMs":24.03}]}
```

The checkout: `202` at once, then the execution with its history (first
part, some events left out: the two reservations run in parallel, and
`charge` is warm from the order above):

```text
{"executionId":"exec-demo-wf","status":"RUNNING","replayed":false,"links":{"self":"/api/checkout/exec-demo-wf"}}
{"id":"exec-demo-wf","workflow":"checkout","status":"SUCCEEDED","input":{...},"history":[
 {"atMs":0.06,"type":"ExecutionStarted"},
 {"atMs":0.17,"type":"StateEntered","state":"Validate"},
 {"atMs":33.61,"type":"TaskSucceeded","state":"Validate","detail":{"coldStart":true,"ms":33.01}},
 {"atMs":33.76,"type":"MapStarted","state":"Reserve","detail":{"items":2,"maxConcurrency":10}},
 {"atMs":33.8,"type":"TaskScheduled","state":"Reserve[0]"},
 {"atMs":33.88,"type":"TaskScheduled","state":"Reserve[1]"},
 {"atMs":57.92,"type":"TaskSucceeded","state":"Reserve[0]","detail":{"coldStart":true,"ms":23.99}},
 {"atMs":61.3,"type":"TaskSucceeded","state":"Reserve[1]","detail":{"coldStart":true,"ms":27.32}},
 {"atMs":61.33,"type":"MapSucceeded","state":"Reserve"},
 {"atMs":61.35,"type":"StateEntered","state":"Charge"},
 {"atMs":76.84,"type":"TaskSucceeded","state":"Charge","detail":{"coldStart":false,"ms":15.34}}, ...
```

The log of one of the two parallel reservations, by its own request id:

```json
{"requestId":"exec-demo-wf.Reserve.0.1","lines":[{"ts":"2026-12-27T09:28:23.977Z","level":"info","msg":"REPORT","service":"faas","requestId":"exec-demo-wf.Reserve.0.1","function":"reserve-stock","instanceId":"reserve-stock#7","provisioned":false,"coldStart":true,"initMs":15.67,"initBilledMs":16,"durationMs":8.93,"billedMs":9,"waitMs":0,"memoryMb":256,"maxMemoryUsedMb":70,"outcome":"ok","source":"workflow","attempt":1,"latencyMs":24.36}]}
```

The checkout that cannot notify (some events left out): three tries, then
the refund, then the stock, and one charge with one refund:

```text
{"id":"exec-demo-refund","workflow":"checkout","status":"FAILED","input":{...},"history":[ ...
 {"atMs":37.98,"type":"TaskSucceeded","state":"Charge","detail":{"coldStart":false,"ms":16.39}},
 {"atMs":38,"type":"StateEntered","state":"Notify"}, ...
 {"atMs":666.02,"type":"CatchTaken","state":"Notify","detail":"error: injected fault: downstream unavailable"},
 {"atMs":666.03,"type":"StateEntered","state":"Refund"},
 {"atMs":741.62,"type":"TaskSucceeded","state":"Refund","detail":{"coldStart":true,"ms":75.25}},
 {"atMs":741.65,"type":"StateEntered","state":"Release"}, ...
 {"atMs":770.03,"type":"ExecutionFailed","detail":"checkout failed; reserved stock released"}], ...
 "output":{ ... "refund":{"orderId":"ord-demo-3","refundedCents":611,"closed":true,"replayed":false}}, ...
{"orderId":"ord-demo-3","charges":1,"refunds":1,"totals":{"calls":4,"charges":3,"keyReplays":0,"amountCents":6978,"refunds":1,"refundedCents":611,"orders":3,"doubleCharged":0,"extraCharges":0}}
```

`GET /health` at the end:

```json
{"status":"ok","account":{"inUse":0,"limit":1000},"instances":{"get-product":1,"create-order":1,"charge":2,"refund":1,"validate-order":1,"reserve-stock":2,"release-stock":1,"notify":1,"report":0},"asyncDepth":0,"payments":{"depth":0,"dlq":0},"asyncDlq":0,"db":{"open":1,"max":100}}
```

## Tests

`make test` runs 135 tests in about 10 s. Every timing test runs on the
virtual clock (`SimClock`) with seeded randomness, so nothing depends on
the speed of the machine; HTTP tests bind port 0.

* **Unit** ([tests/unit/](tests/unit/)): init and handler measured apart,
  warm reuse, one instance per concurrent request, module state kept on a
  warm instance and lost on a new one, scale to zero, CPU by memory;
  account, reserved (cap and guarantee), refused reservations, burst
  limit, `reserved: 0`; provisioned instances (no cold start, counted and
  billed when idle, never scaled to zero, replaced after a timeout,
  retired when shrunk); timeouts, out of memory with a leak, deferred
  code only on success, billing in whole milliseconds, injected faults,
  `REPORT` lines; async retries at 1 and 2 minutes, throttles not counted
  as attempts, maximum event age, an outage, backoff with jitter;
  routing and lane balance, sticky against modulo, visibility timeout
  redelivery, `maxReceives`, partial batch failures, ordered lanes with
  failures and concurrency, poller concurrency and rebalancing; the
  payment provider and idempotency keys, the store's claim, lease and
  takeover, eventual reads, all four charge modes; refunds (once however
  often they run, nothing when the card was never charged, only this
  checkout's own charge, a closed order in every charge mode); the database limit,
  pools per instance, the proxy (ordering, timeouts, 50 instances); the
  orchestrator (parallel map, compensation with and without a refund, a
  refund that never works, retries, `maxConcurrency`, `retryOn`, one
  execution per key); cost (GB-seconds, linear against step growth, break-even,
  memory tuning, provisioned pricing); capacity; metrics, percentiles,
  logs and request ids; determinism of the worked examples.
* **Integration** ([tests/integration/](tests/integration/)): the HTTP API
  over real sockets: a cold then warm product read with the platform
  headers, 400/404/405, an order created once and charged once on a
  repeated `POST`, validation, async invocation, 429 with `Retry-After`,
  504 on a timeout, the checkout workflow, functions, queues, DLQs,
  health, metrics and logs, a request id on every answer, the logs of
  parallel steps, a broken request target that gets a 400, an empty admin
  token that opens nothing; and a small real load run (8 clients).
* **Regression** ([tests/regression/](tests/regression/)): every worked
  example and the load simulation against the golden files, the README's
  headline claims, and 20 named bugs:
  `bug_timeout_after_charge_charges_twice`,
  `bug_visibility_timeout_shorter_than_function_redelivers`,
  `bug_check_then_act_idempotency_charges_twice_under_concurrency`,
  `bug_only_store_plus_key_survives_every_duplicate`,
  `bug_direct_pool_per_instance_exhausts_database`,
  `bug_noisy_neighbour_throttles_api_without_reservation`,
  `bug_unordered_consumers_apply_stale_update`,
  `bug_memory_leak_across_warm_invocations_ooms`,
  `bug_compensation_races_running_reservation`,
  `bug_low_max_receives_dead_letters_throttled_messages`,
  `bug_scale_to_zero_drops_provisioned_capacity`,
  `bug_db_proxy_hides_connection_errors_behind_queueing`,
  `bug_failed_checkout_keeps_the_charge`,
  `bug_charge_that_timed_out_is_never_refunded`,
  `bug_refund_retried_pays_back_twice`,
  `bug_refunded_order_counts_as_paid`,
  `bug_refund_takes_back_someone_elses_payment`,
  `bug_oldest_message_age_hides_messages_waiting_for_a_retry`,
  `bug_payments_visibility_timeout_below_six_function_timeouts`,
  `bug_removed_reservation_stays_in_metrics`. Three more run over HTTP, in
  the integration tests: `bug_parallel_step_logs_cannot_be_fetched`,
  `bug_admin_answers_carry_no_request_id` and
  `bug_checkout_posted_twice_runs_twice`.

## Further reading

* Eric Jonas and others, [Cloud Programming Simplified: A Berkeley View on Serverless Computing](https://arxiv.org/abs/1902.03383), 2019.
* Mohammad Shahrad and others, "Serverless in the Wild: Characterizing and Optimizing the Serverless Workload at a Large Cloud Provider", USENIX ATC 2020 (cold starts and keep-alive policies from real traces).
* Alexandru Agache and others, "Firecracker: Lightweight Virtualization for Serverless Applications", NSDI 2020.
* Joseph M. Hellerstein and others, "Serverless Computing: One Step Forward, Two Steps Back", CIDR 2019.
* AWS documentation, [Lambda concurrency](https://docs.aws.amazon.com/lambda/latest/dg/lambda-concurrency.html), [asynchronous invocation](https://docs.aws.amazon.com/lambda/latest/dg/invocation-async.html) and [using Lambda with Amazon SQS](https://docs.aws.amazon.com/lambda/latest/dg/with-sqs.html).
* AWS documentation, [Amazon RDS Proxy](https://docs.aws.amazon.com/AmazonRDS/latest/UserGuide/rds-proxy.html) and [AWS Step Functions](https://docs.aws.amazon.com/step-functions/latest/dg/welcome.html).
* Google Cloud documentation, [Cloud Run functions](https://cloud.google.com/functions/docs).
* Microsoft documentation, [Azure Functions hosting options](https://learn.microsoft.com/azure/azure-functions/functions-scale) and [Durable Functions](https://learn.microsoft.com/azure/azure-functions/durable/durable-functions-overview).
* Cloudflare documentation, [How Workers works](https://developers.cloudflare.com/workers/reference/how-workers-works/).
* Stripe documentation, [Idempotent requests](https://docs.stripe.com/api/idempotent_requests).
* Pat Helland, "Idempotence Is Not a Medical Condition", ACM Queue, 2012.
* Peter Sbarski, Yan Cui and Ajay Nair, *Serverless Architectures on AWS*, second edition, Manning 2022.
