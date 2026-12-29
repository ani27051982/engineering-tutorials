# Retry with backoff (Go)

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/go--system-design-patterns-retry-backoff.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/go.yml)

Author: Animesh Kumar Dubey

The basic version is in [designpatterns/go/microservices/retry](../../../designpatterns/go/microservices/retry/); this lesson is the production-scale version.

A call over a network fails now and then for reasons that go away by
themselves: a replica restarts, a connection is reset, a server sheds load
for a second. Retrying hides those failures from the user. Retrying badly
does the opposite: every client retries at the same moment, every layer of
a call chain multiplies the retries of the layer below, and a server that
was down for ten seconds comes back to six times its normal load and goes
straight down again. This lesson builds a retry policy that is safe to run
everywhere: seven delay policies with and without jitter, an overall
deadline with per-try timeouts, a classifier that knows which failures may
be retried (idempotent methods, `429` and `503` with `Retry-After`,
connection resets), retry budgets, server push-back and hedged requests. A
virtual-clock simulation shows what each choice does to a server during a
10 s outage, and a real HTTP client and server pair count every attempt and
retry on `GET /metrics`.

![Architecture](docs/architecture.png)

## When to use it, and when not

Use retries with backoff when:

- the failure is likely to be transient: `503`, `429`, `502`, `504`, a
  connection reset or refused, a per-try timeout;
- the operation is idempotent (`GET`, `PUT`, `DELETE`) or carries an
  idempotency key the server honours, so a second attempt cannot do the
  work twice;
- the caller still has time: a retry that cannot finish before the
  caller's deadline only adds load.

Do not retry when:

- the answer is final: `400`, `404`, `409`, `422`, and usually `500` (a bug
  rarely fixes itself in 100 ms);
- the request is a `POST` without an idempotency key and the server may
  already have acted on it (the reply was lost, not the request);
- you are a middle layer and the layer above you already retries: retry at
  one layer, normally the one closest to the failure or the edge;
- the server told you not to (`X-Retry-Pushback-Ms: -1` here, the gRPC
  `grpc-retry-pushback-ms` header in gRPC), or asked you to wait longer than
  the caller can.

## Requirements

Functional:

- Make up to `MaxAttempts` attempts, the first try included (left unset: one
  attempt, no retry), with one of seven delay policies: immediate, fixed,
  exponential, capped, full jitter, equal jitter, decorrelated jitter.
- Never retry a non-idempotent request without an `Idempotency-Key`,
  except when no connection was made (the request never left) or the server
  answered `429` (it says it did nothing).
- Honour `Retry-After` in seconds or as an HTTP date, up to 30 s; wait the
  longer of the backoff and `Retry-After`.
- Stop at the caller's deadline; give each try the smaller of the per-try
  timeout and what is left.
- Spend at most 10% extra requests on retries per destination (retry
  budget), plus the tokens saved before and an optional floor per second,
  and stop when the server pushes back.
- Keep one `X-Request-Id` and the same body for every attempt; send
  `X-Retry-Attempt: n` so the server can count retries.
- Hedge: send a second copy after the p95 latency, take the first answer,
  cancel the other.

Non-functional (all checked by tests):

- During a 10 s outage, retries must not raise the load on the server above
  1.6x normal (measured: 1.54x with the budget, 6.1x to 6.4x without).
- After the server is back, recovery within 5 s (measured: 4 s with the
  budget, 13 s with full jitter alone, 20 s without jitter).
- Retry amplification across 3 layers at most 3x (measured: 27x when every
  layer retries, 3x or 1.33x with the fixes).
- Hedging after p95 costs at most 6% extra requests (measured: 5.09%) and
  cuts p99 from 346 ms to 50 ms.
- The client's and the server's metrics agree on every attempt and retry
  (real HTTP run: 4,400 attempts and 400 retries on both sides).

## Architecture

```mermaid
flowchart LR
    caller[Caller with a deadline] --> do[Client.Do]
    do -- "attempt n, same X-Request-Id" --> srv[Server: instrument]
    srv --> shed{in flight > capacity?}
    shed -- yes --> r503[503 Retry-After: 1]
    shed -- no --> work[GET /work or POST /orders]
    work --> idem[IdempotencyStore]
    r503 -. answer .-> cls[Classify]
    work -. answer .-> cls
    cls --> next[Policy.Next]
    budget[(Retry budget)] --> next
    next -- "sleep max(backoff, Retry-After)" --> do
    next -- stop --> caller
    do --> m[(client metrics and logs)]
    srv --> sm[(server metrics, GET /metrics)]
```

The package is one Go module, `go 1.22`, standard library only:

| File | What it does |
| --- | --- |
| `backoff.go` | The seven delay policies, overflow safe, with an injected random source |
| `classify.go` | Turns one attempt (status, headers, error) into retry or stop, with a reason |
| `policy.go` | `Policy.Next`: the single decision function; `Do` runs it with per-try timeouts |
| `budget.go` | Retry budget (Finagle style token bucket) and one budget per destination |
| `hedge.go` | Latency tracker and hedged requests that cancel the loser |
| `idempotency.go` | Idempotency-key store and an in-memory versioned store whose writes can be conditional, like a `PUT` with `If-Match` |
| `partition.go` | Consistent-hash ring used to give each shard its own budget |
| `amplification.go` | A chain of layers, each with its own policy, to measure amplification |
| `client.go`, `server.go` | The real HTTP client and the demo server |
| `metrics.go` | Counters, gauges and histograms in Prometheus text format |
| `internal/sim` | Virtual-clock outage and herd simulations and the real HTTP load run |
| `internal/scenarios` | The worked examples, written to `tests/regression/golden/*.json` |

The important design choice is that `Policy.Next` reads no clock, does not
sleep and does no I/O: it takes the attempt number, the verdict on the last
attempt, the previous delay, the time and the deadline, and returns either a
delay or a stop reason. Its only side effects are the token it takes from
the budget and the jitter it draws, so call it once per attempt. The real
client and the simulation call the same function, so the simulation measures
the code that runs in production, not a model of it.

## How it works

![Algorithms](docs/algorithms.png)

### The decision after every failed attempt

`Policy.Next` checks, in this order:

1. Is the failure retryable at all? `Classify` answers retry or stop with
   a reason (`status_503`, `connection_reset`, `not_idempotent`, ...). A
   push-back of `-1` (or one that is not a number) stops at once; a positive
   one is a wait in milliseconds, treated like `Retry-After`.
2. Was this the last attempt? Stop with `max_attempts`.
3. Delay = backoff for this attempt. If the server sent `Retry-After`, the
   delay is the longer of the two; if `Retry-After` is above 30 s, stop with
   `retry_after_too_long`.
4. If now + delay is at or past the deadline, stop with `deadline` instead
   of sleeping and then failing.
5. Take one token from the retry budget; if there is none, stop with
   `budget_exhausted`.

The order matters. Most steps have a bug fixed in `tests/regression`: a short
`Retry-After` once shortened the backoff, a retry slept past the deadline,
and so on.

One limit to know: when `Retry-After` is the longer one, the client waits
exactly that long, with no jitter on top. Clients that were all told
`Retry-After: 1` at the same moment come back at the same moment. In
production, add a random extra wait on the client, or let the server send
different values.

### Backoff policies

With base `b`, cap `c` and attempt `n` (the delay before retry `n`):

| Policy | Delay | Note |
| --- | --- | --- |
| immediate | 0 | Also what a `Policy` with no `Backoff` does; highest peak and lowest success in the outage simulation with 6 attempts |
| fixed | `b` | Every failed client retries in lock step |
| exponential | `b x 2^(n-1)` | Spreads attempts out in time but not between clients |
| capped | `min(c, b x 2^(n-1))` | Bounds the wait; still in lock step |
| full jitter | `random(0, capped)` | Mean half of capped; clients spread over the whole window |
| equal jitter | `capped/2 + random(0, capped/2)` | Never retries almost at once |
| decorrelated jitter | `min(c, random(b, 3 x previous))` | Depends on the previous delay, not on `n` |

`2^(n-1)` is computed with a guard: before the fix in
`TestRegression_ExponentialBackoffOverflowedToANegativeDelay`, the delay
before retry 38 (base 100 ms) shifted into the sign bit and became negative,
so the client retried in a tight loop.

The jitter needs a random source that differs between processes. A `Policy`
with no `Rand` uses the one that Go seeds afresh in every process; a fixed
seed there would give every client the same "random" delays, which is the
same as no jitter (`TestRegression_DefaultJitterWasTheSameInEveryProcess`).
The simulations and most tests pass a seeded `Rand` on purpose, to get the
same numbers every time.

### What is retryable

| Failure | Idempotent request (`GET`, `HEAD`, `OPTIONS`, `PUT`, `DELETE`, or any method with an `Idempotency-Key`) | `POST` / `PATCH` without a key |
| --- | --- | --- |
| `429 Too Many Requests` | retry, honour `Retry-After` | retry (the server says it did nothing) |
| `408`, `502`, `503`, `504` | retry, honour `Retry-After` | stop: `not_idempotent` |
| connection refused (`connection_refused`), name not found or connect timeout (`dial_error`) | retry | retry (nothing was sent) |
| connection reset, EOF, per-try timeout | retry | stop: the server may have acted |
| `500` and other `5xx` | stop | stop |
| `4xx` | stop | stop |
| caller cancelled or deadline passed | stop | stop |

### Deadline and per-try timeouts

The caller owns the deadline; each try gets `min(PerTryTimeout, deadline -
now)`. The second term means that no try is planned to outlive the caller. A
Go context inherits the deadline of its parent anyway; the simulation, or a
client that sends its timeout to the server in a header, has only this
number. `TestRegression_PerTryTimeoutLongerThanWhatWasLeftOfTheDeadline`
covers it.

### Retry budget

The budget is a token bucket in milli-tokens: every original request
deposits `0.1` tokens, every retry withdraws `1`, the bucket holds at most
`cap` tokens, and a small floor (`minPerSecond`) lets a quiet client still
retry. Retries are therefore at most 10% of requests, plus the saved tokens
once, plus `minPerSecond` a second, whatever happens downstream. The floor
matters at low rates: the demo server uses a floor of 5, so at 10 calls a
second it allows 6 retries a second in an outage, 60% (5 from the floor and
1 from the 10%). In the simulations the floor is 0. Integer milli-tokens are
deliberate: with `float64`, ten deposits of `0.1` add up to
`0.9999999999999999`, which is less than one, and the retry the client
earned was denied (`TestRegression_BudgetFloatDriftDeniedTheRetryEarned`).

### Hedged requests

A hedge is not a retry after a failure; it is a second copy sent because
the first is slow. `Hedger` sends the copy once the first try has run for
the tracked p95 latency, takes the first answer and cancels the other
context. The cost is the extra requests; at the p95 it is about 5%.

### Retry amplification

Three layers that each try 3 times turn one user request into `3 x 3 x 3 =
27` calls on the bottom service, exactly while it is failing.
`TestRetryAmplificationThreeLayersIs27x` proves it with the real `Policy`
and `TestThreeHTTPLayersAmplify27xAndTheFixes` proves it over real HTTP.
Three fixes are measured: retry only at one layer (3 calls), a 10% budget at
every layer (1.33 calls) and push-back, where a layer that gave up after
its own retries answers with `X-Retry-Pushback-Ms: -1` so the layers above
do not retry (3 calls). Push-back must come from the layer that did the
retrying: if every layer pushes back and only the top layer retries,
nothing retries at all
(`TestPushbackFromALayerThatDidNotRetryStopsAllRetries`). A layer passes a
final answer such as `400` on unchanged; as a `503` it would look transient,
and the layers above would send it to the bottom 9 times
(`TestRegression_LayerTurnedA400IntoARetryable503`).

## Worked examples

All numbers below are copied from `make run-all` and from the golden files
in `tests/regression/golden/`.

### Example 1: backoff policies (`backoff_policies.json`)

Base 100 ms, cap 2 s, seed 42; delays before retries 1 to 8 in ms, and the
mean and spread of retry 5 over 10,000 clients:

```
fixed                [100 100 100 100 100 100 100 100]  (retry 5: mean 100 ms, spread 0 ms)
exponential          [100 200 400 800 1600 3200 6400 12800]  (retry 5: mean 1600 ms, spread 0 ms)
capped               [100 200 400 800 1600 2000 2000 2000]  (retry 5: mean 1600 ms, spread 0 ms)
full-jitter          [45.4 194.54 287.65 276.3 1341.39 1889.57 524 734.03]  (retry 5: mean 804 ms, spread 461 ms)
equal-jitter         [72.7 197.27 343.83 538.15 1470.7 1944.79 1262 1367.02]  (retry 5: mean 1202 ms, spread 231 ms)
decorrelated-jitter  [190.8 559.5 1235.15 1345.25 2000 2000 1645.8 1875.4]  (retry 5: mean 1001 ms, spread 681 ms)
deadline 1 s, 300 ms per try, server never answers:
  attempt 1 at    0 ms, timeout 300 ms, ends  300 ms: retry after 100 ms
  attempt 2 at  400 ms, timeout 300 ms, ends  700 ms: retry after 200 ms
  attempt 3 at  900 ms, timeout 100 ms, ends 1000 ms: stop: deadline
```

A spread of 0 ms means every client that failed together retries together.
Uncapped exponential backoff waits 25.5 s over 8 retries, longer than most
callers will wait.

### Example 2: which failures are retried (`retryable_errors.json`)

```
503 Service Unavailable                      GET    -> retry after 100 ms
503 with Retry-After: 2                      GET    -> retry after 2000 ms
503 on a POST                                POST   -> stop: not_idempotent
503 on a POST with Idempotency-Key           POST   -> retry after 100 ms
429 with Retry-After: 1 on a POST            POST   -> retry after 1000 ms
429 with Retry-After as a date 120 s ahead   GET    -> stop: retry_after_too_long
503 with X-Retry-Pushback-Ms: -1             GET    -> stop: pushback
500 Internal Server Error                    GET    -> stop: status_500
connection reset on a POST                   POST   -> stop: not_idempotent
connection refused on a POST                 POST   -> retry after 100 ms
caller cancelled                             GET    -> stop: canceled
```

(17 cases in the golden file; the rest are in the diagram.)

### Example 3: retry amplification (`retry_amplification.json`)

1,000 user requests; the bottom service is down, or fails 10% of calls:

```
1 layer(s), 3 attempts each                     3.00 calls per request when down,  99.80% success when flaky
2 layer(s), 3 attempts each                     9.00 calls per request when down, 100.00% success when flaky
3 layer(s), 3 attempts each                    27.00 calls per request when down, 100.00% success when flaky
4 layer(s), 3 attempts each                    81.00 calls per request when down, 100.00% success when flaky
5 layer(s), 3 attempts each                   243.00 calls per request when down, 100.00% success when flaky
3 layers, retry only at the top                 3.00 calls per request when down,  99.80% success when flaky
3 layers, 10% retry budget per layer            1.33 calls per request when down, 100.00% success when flaky
3 layers, push-back when a layer gives up       3.00 calls per request when down,  99.80% success when flaky
```

Retrying at one layer costs 0.2% of requests when the bottom is flaky (the
ones that fail 3 times in a row) and saves 24 calls per request when it is
down.

### Example 4: thundering herd (`thundering_herd.json`)

1,000 clients fail at the same moment; the server serves 20 requests per
10 ms; 10 attempts, base 100 ms, cap 5 s:

```
policy                   succeeded gave up  retries   busiest 10 ms   50% done   99% done   last done
exponential, no jitter         180     820     8280     1000 (50.0x)      never      never     21.31 s
equal jitter                  1000       0     2660      220 (11.0x)     0.47 s     1.32 s      1.37 s
full jitter                   1000       0     2463      145 ( 7.2x)     0.24 s     0.98 s      1.98 s
decorrelated jitter           1000       0     1661       65 ( 3.2x)     0.40 s     1.03 s      1.17 s
```

Without jitter all clients that still wait (1,000, then 980, then 960, ...)
come back in the same 10 ms slot every time, 20 get served, and after 10
attempts 820 give up. With any jitter all 1,000 are served within 2 s.
Decorrelated jitter needed the fewest retries here; full jitter got half the
clients done soonest.

### Example 5: hedged requests (`hedged_requests.json`)

19,000 requests to two replicas whose latency has a long tail:

```
no hedging         p50  11.30  p95  38.04  p99 346.44  p99.9 492.94 ms,  0.00% extra requests
hedge after p50    p50  11.30  p95  22.34  p99  25.20  p99.9  52.16 ms, 50.07% extra requests
hedge after p90    p50  11.30  p95  26.12  p99  34.60  p99.9  57.88 ms, 10.08% extra requests
hedge after p95    p50  11.30  p95  38.04  p99  50.17  p99.9  78.82 ms,  5.09% extra requests
hedge after p99    p50  11.30  p95  38.04  p99 300.00  p99.9 367.71 ms,  1.35% extra requests
```

Hedging after the p95 buys a 7x better p99 for 5% more requests. Hedging
after the p50 is better still, but sends 50% more requests. The model draws
every latency independently of the load, so it shows the gain but not the
harm: on real servers that are already busy, 50% more requests make every
answer slower.

### Example 6: a 10 s outage (`load_test_simulation.json`)

See the load test section below for the workload and the table.

### Live checks over real HTTP (from `make run-all`)

```
[ok  ] GET /work after two 503s: status 200 in 3 attempts
[ok  ] 503 with Retry-After: 2 made the client wait [2s]
[ok  ] a reset connection is retried for a GET (connection_reset)
[ok  ] POST without a key, reply lost after commit: not retried, client sees 503, 1 order created
[ok  ] POST with Idempotency-Key: retried, client sees 201, 1 order created, answer replayed
[ok  ] 503 with X-Retry-Pushback-Ms: -1 is not retried (pushback)
[ok  ] 3 HTTP layers x 3 attempts, bottom down, push-back false: 27 calls reached the bottom
[ok  ] 3 HTTP layers x 3 attempts, bottom down, push-back true: 3 calls reached the bottom
[ok  ] /metrics: client attempts 11 = server requests 11, client retries 5
```

## Real-world examples

- **AWS SDKs** retry throttling and transient errors with exponential
  backoff and jitter, and newer SDK versions add a client-side retry quota
  (a token bucket) so that retries stop when most calls fail. Marc Brooker's
  2015 AWS Architecture Blog post "Exponential Backoff And Jitter" compared
  full, equal and decorrelated jitter with a simulation much like Example 4.
- **gRPC** has retry policies in its service config with
  `maxAttempts`, exponential backoff with jitter, retryable status codes,
  retry throttling (a token bucket per channel) and server push-back with
  the `grpc-retry-pushback-ms` metadata, plus hedging policies. The
  push-back header here is modelled on it.
- **Finagle** (Twitter) introduced `RetryBudget`: a deposit per request and
  a withdrawal per retry, with a minimum per second, as in `budget.go`.
  Envoy and Linkerd also offer retry budgets.
- **Google** describes hedged and tied requests in "The Tail at Scale"
  (Dean and Barroso, 2013), and the SRE book's chapter on cascading failures
  recommends retrying at one layer, using budgets and deadlines.
- **Stripe** uses `Idempotency-Key` on `POST` requests so its client
  libraries can retry safely; the IETF has a draft standard for the header.
- **Go's own `net/http`** retries an idempotent request on a fresh
  connection when a reused keep-alive connection fails before any response.
  `TestGoTransportSilentlyRetriesAResetOnAReusedConnection` shows this
  hidden retry: the client counts one attempt while the server sees two
  requests.

Details of each product change between versions; check their docs before
relying on a specific default.

## Trade-offs

| Choice | Gain | Cost |
| --- | --- | --- |
| More attempts | Survives longer blips | Multiplies load in an outage; 8 attempts made a metastable failure |
| Jitter | Spreads synchronised clients; 7x lower peak in the herd | Some retries come almost at once (full jitter); latency is random |
| Longer backoff cap | Less load during long outages | Users wait longer; most callers have a deadline below the cap |
| Retry budget | Load bounded at about 1.1x, after a short burst from saved tokens | Fewer retries during a real outage of one destination; needs per-destination state |
| Retry at one layer | No amplification | Middle layers must trust that layer, and push-back must be wired through |
| Honour `Retry-After` | Server controls the pace | A hostile or buggy server can make clients wait; capped at 30 s here |
| Hedging | Cuts tail latency | Extra load (5% at p95); only for idempotent, cheap reads |
| Idempotency keys | `POST` can be retried | Server must store keys and answers, with an expiry |

## Back-of-the-envelope

- Normal load 600 req/s, capacity 1,000 req/s: headroom 1.67x.
- During an outage with `k` attempts and no budget, each request becomes
  up to `k` attempts: with 6 attempts, about 3,600 req/s. The simulation
  measured 6.1x to 6.4x normal at the peak: the full `k`, in seconds with a
  few more new requests than the average 600. A `503` is cheaper than real
  work (20% here), but 3,600 x 0.2 = 720 of the server's 1,000 units a second
  are still spent on saying no.
- With a 10% budget the limit is `1 + 0.1 = 1.1x` in steady state, plus the
  saved tokens: 50 clients x 5 tokens = 250 extra retries at the start of
  an outage. Measured peak: 1.54x for one second, then 1.1x.
- Layers multiply: 3 attempts at 3 layers is 27x; at 5 layers 243x. With a
  budget of 10% per layer it is at most `1.1^3 = 1.33x`.
- Hedging at the `q` quantile costs about `1 - q` extra requests: p95 costs
  5%, p50 costs 50%.
- Memory: a budget is 88 bytes; one per destination per client process is
  negligible. An idempotency store needs key + answer per request kept for
  its window: 1,000 req/s x 24 h x 300 bytes = about 26 GB, which is why
  real systems keep keys for hours, not forever.

## Failure modes

- **Retry storm.** Everybody retries while the server is down, the server
  comes back to several times its normal load and falls over again. Fix:
  budget, jitter, push-back. Shown in Example 6.
- **Metastable failure.** With 8 attempts and no budget the retries alone
  keep the server overloaded after it is healthy again: success 28.05% and
  the load never comes back to normal within the 60 s run. The trigger (the
  outage) is gone; the retries sustain the failure.
- **Synchronised retries.** Clients that failed together retry together if
  there is no jitter (Example 4).
- **Duplicate side effects.** A `POST` whose reply was lost is retried and
  the order is created twice
  (`TestAnomalyRetriedPostCreatesADuplicateOrder`).
- **Lost update.** A delayed retry of an unconditional `PUT` overwrites a
  newer write (`TestAnomalyDelayedRetryOfPutLosesANewerWrite`).
- **Retries past the deadline.** A retry that cannot finish wastes the
  server's capacity on an answer nobody will read.
- **Hidden retries.** The HTTP library, a proxy or a service mesh may retry
  too; count them in the amplification.

## Going deeper: running it at scale

![Scaling](docs/scaling.png)

### 1. Scaling and partitioning

A retry budget only works if it is kept per destination. One shared budget
for a sharded store lets a dead shard spend all the retry tokens, and the
transient failures of the healthy shards are no longer retried. The lesson
routes keys with a consistent-hash ring (`partition.go`, 4 shards, 64
virtual nodes each) and keeps one budget per shard (`BudgetSet`). A `Policy`
holds one budget, so the caller picks the policy of the shard before the
call, as `internal/scenarios/advanced.go` does; `GET /call` has one
destination and one budget.

`partitioned_budgets.json`: 20,000 requests over 2,000 keys with a Zipf
distribution; the hot key carries 16.3% of traffic and lives on `s1`, which
gets 35.79% of all requests. One shard is dead; healthy shards fail 3% of
tries; 3 attempts; budget 10%, cap 10.

| Configuration | Success on healthy shards | Retries spent on the dead shard | Retries denied on healthy shards |
| --- | --- | --- | --- |
| one shared budget, dead shard is cold (`s2`) | 98.2% | 1,825 | 288 |
| budget per shard, dead shard is cold | 99.99% | 397 | 1 |
| one shared budget, dead shard holds the hot key (`s1`) | 97.83% | 1,908 | 279 |
| budget per shard, dead shard holds the hot key | 100% | 715 | 0 |
| dead shard taken out of the ring, budget per shard | 100% | 0 | 1 |

Rebalancing: removing the dead shard from the ring moved 471 of 2,000 keys,
all of them its own; adding a fifth shard moved 435 (about a fifth, as
consistent hashing promises). A hot key on a dead shard is the worst case
for a shared budget: the dead shard then gets the most requests (35.79%), so
it asks for the most retries.
`TestRegression_DeadShardStarvedTheSharedRetryBudget` keeps this fixed.

At larger scale the same idea applies to every unit of failure: one budget
per upstream cluster, per zone, or per shard, never one per process.

### 2. Consistency

A retry is safe only if doing the operation twice has the same effect as
doing it once. The lesson gives **at-most-once** for a `POST` without a key
(the client does not retry, and may not know whether the order exists),
**exactly-once in effect** for a `POST` with an `Idempotency-Key` (the
server runs it once and replays the stored answer to every retry) and
**linearizable single-key writes** for a conditional write (a compare and
set on a version number, `VersionedStore.PutIf`; the example prints it as a
`PUT` with `If-Match`, but the demo server has no such route). From
`consistency.json`:

| Client | Attempts | Orders created | Client saw |
| --- | --- | --- | --- |
| naive: retries any 503, no key | 2 | 2 | 201 after 2 attempts |
| this policy, `POST` without a key | 1 | 1 | 503, outcome unknown |
| this policy, `POST` with `Idempotency-Key` | 2 | 1 | 201 after 2 attempts |

Lost update by a delayed retry: A writes `x=A`, B writes `x=B`, then A's
retry of its first write arrives. Unconditionally, the final value is `A`
and B's write is lost. With `If-Match: 1` the retry is refused (`412` over
HTTP) and the final value stays `B`. Reusing a key with a different body is
an error (`422`), not a replay. The anomalies are shown in
`TestAnomalyRetriedPostCreatesADuplicateOrder` and
`TestAnomalyDelayedRetryOfPutLosesANewerWrite`; the fixes in
`TestIdempotencyKeyMakesTheRetryExactlyOnceInEffect`,
`TestIdempotencyStoreRunsConcurrentRetriesOnce` and
`TestConditionalPutMakesTheRetrySafe`.

"Exactly once" holds only as long as the store remembers the key. This store
keeps a key for 24 hours after its last use and at most 100,000 keys; when it
is full it answers `503` to a new key, because forgetting a valid one would
let its retry create a second order. It is in memory: after a restart a
retry with an old key creates a second order, and order ids start at 1
again. And the demo has no login, so a key belongs to nobody: two clients
that send the same key and body share one order. A real service keeps the key
in the same database transaction as the order and stores it per customer; see
[idempotency keys](../idempotency-keys/README.md).

### 3. Failure handling

| Failure | How it is detected | Mitigation | Test |
| --- | --- | --- | --- |
| Server down, every client retries | `retry_client_retries_total` rises, budget gauge at 0 | Retry budget 10% | `TestOutageShowsTheStormAndTheBudgetFixingIt` |
| Retries keep the server overloaded after recovery | Load stays above capacity with the trigger gone | Budget; fewer attempts | `TestMetastableFailureWithoutBudget` |
| Clients retry in lock step | Spikes in the per-10 ms load | Jitter | `TestRegression_RetriesWithoutJitterStayedSynchronised` |
| Every layer retries (27x) | Bottom service sees attempts / requests = 27 | Retry at one layer, budget, push-back | `TestRegression_EveryLayerRetriedTurningOneRequestInto27` |
| `POST` reply lost after commit | Reset or 503 after the side effect | No retry without a key; idempotency key | `TestRegression_PostRetriedAfterConnectionResetCreatedADuplicateOrder` |
| Server hangs | Per-try timeout fires | Retry on a fresh try, within the deadline | `TestPerTryTimeoutRetriesAHungServer` |
| Retry would end after the caller's deadline | `now + delay >= deadline` | Stop with `deadline` | `TestRegression_RetrySleptPastTheDeadline` |
| Server overloaded | 503 with `Retry-After` from load shedding | Wait at least `Retry-After` | `TestLoadSheddingAnswers503WithRetryAfter` |
| Server says do not retry | `X-Retry-Pushback-Ms: -1` | Stop with `pushback` | `TestPushbackStopsTheOuterLayers` |
| Slow replica | Try runs past p95 | Hedge, cancel the loser | `TestRegression_HedgeLoserWasNotCancelled` |
| One shard dead | Error rate of each shard's servers (the client metrics here have no shard label; add one per destination) | Budget per shard, remove from ring | `TestRegression_DeadShardStarvedTheSharedRetryBudget` |
| Backoff overflow | Negative delay | Overflow-safe shift and cap | `TestRegression_ExponentialBackoffOverflowedToANegativeDelay` |
| Client dies in the middle of an upload | Reading the body fails | `400`, no order, the key stays free for the retry | `TestRegression_CutUploadCreatedAnOrderAndPoisonedTheKey` |
| Client never finishes its upload | Body incomplete after 10 s | `408`, close the connection, free the place | `TestRegression_UnfinishedUploadHeldACapacitySlotForEver` |
| The work behind a key panics | `defer` runs without a result | Release the key, so that a retry runs the work again | `TestRegression_PanicInTheWorkBlockedItsKeyForEver` |
| A scraper of `/metrics` stops reading | Its write blocks | Build the text first, write it with no lock held | `TestRegression_StuckScraperBlockedEveryCounter` |

### 4. Observability

Client metrics (`client.go`):

- `retry_client_attempts_total{result}`: every attempt, by status code or
  error kind (`200`, `503`, `connection_reset`, ...), counted when the
  attempt ends, not when the call does.
- `retry_client_retries_total{reason}`: every retry, by the failure it
  retried.
- `retry_client_requests_total{outcome}`: finished calls, `ok` or the stop
  reason (`max_attempts`, `deadline`, `canceled`, `budget_exhausted`,
  `retry_after_too_long`, `pushback`, `not_idempotent`, `status_500`, ...).
- `retry_client_request_duration_seconds`: latency the caller saw, retries
  and backoff included (histogram; p50, p95, p99).
- `retry_client_budget_tokens`: tokens left (gauge).

Server metrics (`server.go`), for `/work` and `/orders`:
`retry_server_requests_total{route,code}`,
`retry_server_retried_requests_total{route}` (from `X-Retry-Attempt`),
`retry_server_side_effects_total{route}`,
`retry_server_idempotent_replays_total{route}`,
`retry_server_request_duration_seconds` and the gauge
`retry_server_in_flight_requests`. Both are on `GET /metrics` in Prometheus
text format.

Logs are JSON (`log/slog`): one `attempt` line when an attempt ends, with
`request_id`, `attempt`, `result` (the same value as the metric label),
`verdict`, `will_retry` and `backoff_ms`, one `request` line per call with
the attempts, outcome and duration, and one `served` line per request to
`/work` or `/orders` on the server with the same `request_id`. One request id
across all attempts lets you see a whole retry sequence with one search
(`TestRegression_RetryChangedTheRequestIDAndLostTheBody`). Generated ids are a
prefix and a number that starts at 1 in every process, so give each process
its own `IDPrefix` when several write to one log store.

SLIs, SLOs and alerts:

| SLI | SLO | Alert |
| --- | --- | --- |
| Success ratio: `requests_total{outcome="ok"}` / all requests | 99.9% over 30 days | Burn rate over 14.4x for 1 h (page) |
| Retry ratio: `retries_total` / `requests_total` | below 5% | Above 8% for 10 min: the 10% budget is almost spent (ticket). A budget with no floor holds the ratio at 10%, so an alert "above 10%" stays quiet |
| Budget exhaustion: `requests_total{outcome="budget_exhausted"}` | 0 in normal operation | Any for 5 min: a dependency is down (page owner of the dependency) |
| Amplification: server requests / client requests | below 1.1 | Above 1.5 for 5 min: someone retries without a budget |
| Caller p99 latency with retries | below 500 ms | Above for 15 min |

`TestServerHealthAndMetrics`, `TestRetriesTransient503AndBothSidesCountIt`
and `TestRealHTTPLoadRun` check that the counters match what happened.

### 5. Load test

`make load-test` runs the virtual-clock simulations (the same numbers on
every machine, also kept in `load_test_simulation.json` and checked by
`TestGoldenFiles`) and then a short real HTTP run.

Workload: 50 clients x 12 req/s = 600 req/s, server capacity 1,000 req/s,
a `503` costs 20% of a request; the server is down from 10 s to 20 s and
comes back with 20% capacity rising to 100% over 5 s; 60 s of new
requests, 15 s deadline; retrying configurations use 6 attempts, base
250 ms, cap 5 s; the budget is 10% per client. "Recovery" is the time after
the server is back until overload `503`s stay below 1% of attempts. The
latencies are those of all requests, the failed ones too (a request that
gives up at once is a fast one).

```
configuration                          requests  success  attempts  per req  peak load   recovery    p50 ms    p95 ms    p99 ms
no retries                                35865   81.38%     35865    1.000      1.14x        4 s      14.8      37.6      53.7
immediate retries                         35865   71.69%     86642    2.416      6.44x        7 s      13.6      36.4      52.6
exponential, no jitter                    35865   75.18%     99152    2.765      6.15x       20 s      26.1    7767.9    7784.0
full jitter                               35865   73.31%     92404    2.576      6.11x       13 s      24.2    5228.1    6205.0
full jitter + 10% budget                  35865   81.40%     36853    1.028      1.54x        4 s      15.2      43.7     175.4
```

What it shows:

- Every retrying configuration without a budget pushes the server to about
  6x its normal load and has a lower success rate than not retrying at all:
  the retries take the capacity of the warm-up away from new requests.
- Jitter alone does not fix an outage longer than the retry window. It
  shortens the recovery from 20 s to 13 s, because its waits are half as
  long on average and the retries of the outage end sooner, but the peak is
  as high (6.11x and 6.15x). Immediate retries recover sooner only because
  the clients give up sooner.
- The budget keeps the peak at 1.54x, recovers as fast as no retries, and
  succeeds as often: 6 more of 35,865 requests, thanks to the few retries it
  allows in the last seconds of the outage and during the warm-up. In this
  run no request fails while the server is healthy; where some do, as in the
  partitioned example above, those are the failures a budget still lets the
  client hide.

The same outage with 8 attempts:

```
configuration                          requests  success  attempts  per req  peak load   recovery    p50 ms    p95 ms    p99 ms
full jitter, 8 attempts                   35865   28.05%    240734    6.712      8.28x      never    7904.0   12468.5   13901.2
full jitter + 10% budget, 8 attempts      35865   81.40%     36853    1.028      1.54x        4 s      15.2      43.7     175.4
```

Two more attempts turn a slow recovery into a metastable failure. With the
budget the number of attempts no longer matters.

The real HTTP run starts the server on a free port, sends 4,000 `GET /work`
requests from 16 clients where every 10th first try answers `503`, and
checks correctness only: no errors, and the client's and server's
`/metrics` agree on every attempt and retry. Sample run on a 4-core shared
machine (machine-dependent; the throughput is not asserted anywhere):

```
4000 requests in 0.11s: 35681 req/s, p50 0.20 ms, p95 1.44 ms, p99 3.07 ms, errors 0
/metrics: client attempts 4400, client retries 400, server requests 4400, server 503s 400, server saw retries 400
OK: no errors, and the client's and the server's metrics agree on every attempt and retry
```

### 6. Capacity planning

Plan the server for the load retries can produce, not the load users send:

- Steady state: `normal x (1 + budget ratio)`. 600 x 1.1 = 660 req/s, below
  the 1,000 req/s capacity.
- Outage start: add the saved tokens, `clients x cap`. 50 x 5 = 250 retries
  in the first second; measured peak 921 req/s (1.54x), still below
  capacity.
- Warm-up: a server back at 20% capacity (200 req/s) cannot serve even the
  normal 600 req/s. No retry policy fixes that; only load shedding with
  `503` and `Retry-After`, and a budget so the shed load does not come back
  multiplied.
- Without a budget, plan for `attempts x normal`: 6 x 600 = 3,600 req/s of
  attempts. Nobody provisions for that, which is the point of the budget.
- Hedging at p95 adds 5%: plan 600 x 1.05 = 630 req/s for a hedged read
  path.

What changes at 10x and 100x:

| Scale | What changes |
| --- | --- |
| 10x (6,000 req/s, 500 clients) | Saved tokens at the start of an outage: 500 x 5 = 2,500 retries in one second, so lower the cap or give the floor (`minPerSecond`) per process a smaller value. Budgets must be per destination (per shard, per zone), or one bad shard eats them. Alert on amplification, because more teams means more layers that retry. |
| 100x (60,000 req/s, 5,000 client processes, many services) | Per-process budgets add up to a lot of retries in total, so the server must push back (`Retry-After`, push-back header) and shed load itself. Retries move to the edge or to a service mesh with one policy for everyone; middle layers stop retrying. Idempotency stores become a sharded service with key expiry. Hedging is limited to the few read paths where the tail matters, and also budgeted. |

## API

| Method and path | What it does |
| --- | --- |
| `GET /health` | `{"status":"ok"}` |
| `GET /metrics` | Prometheus text: client and server metrics above |
| `GET /work` | A small idempotent job; subject to load shedding and injected faults |
| `POST /orders` | Creates an order (the body is not parsed, only compared); with `Idempotency-Key` runs once and replays the answer (`Idempotent-Replayed: true`), `422` if the key is reused with another body. `400` for a body that is cut short or a key above 255 bytes, `408` for a body that takes over 10 s, `413` above 1 MiB |
| `POST /admin/fault?mode=503&count=2` | Injects a fault: `mode` is an error status (`503`, `429`, `500`, any from 400 to 599), `reset`, `slow` or `after-commit`; also `for`, `every`, `retry_after`, `pushback`, `delay` (for `slow`, at most 1 minute), `first_tries_only`. Without `count`, `for` or `every` each request fails until `/admin/clear`; `400` for any other mode or a negative number |
| `POST /admin/clear` | Removes the fault |
| `GET /call?policy=full-jitter&attempts=4&base_ms=10&cap_ms=50` | Runs the retrying client against this server's `/work` (or `path`, `method`, `key`, `timeout_ms`) and reports every attempt; `502` when the call did not succeed, `400` for `attempts` outside 1 to 100, milliseconds outside 0 to 60,000 or a `path` that leads back to `/call` |

The demo has no login: whoever reaches the port can inject faults and read
the metrics. That is why it listens on `127.0.0.1` by default; a real
service keeps `/admin` and `/metrics` on an internal port and checks the
caller.

Example: two injected `503`s, then `GET /call`:

```json
{"attempts":3,"delays_ms":[6.014,7.251],"outcome":"ok","policy":"full-jitter","request_id":"call-000001","retries":2,"upstream_body":{"n":1,"ok":true},"upstream_status":200,"verdicts":["status_503","status_503","ok"]}
```

## How to run

```
make test        # unit, integration and regression tests (well under a minute)
make run         # the server on http://127.0.0.1:18104
make run-all     # every worked example, then a real smoke check on port 18104
make load-test   # outage, metastable and herd simulations, then a real HTTP run
make golden      # rewrite tests/regression/golden/*.json
```

With `make run` going, in another terminal:

```
curl -s http://127.0.0.1:18104/health
curl -s -X POST 'http://127.0.0.1:18104/admin/fault?mode=503&count=2'
curl -s 'http://127.0.0.1:18104/call?policy=full-jitter&attempts=4&base_ms=10&cap_ms=50'
curl -s -X POST http://127.0.0.1:18104/orders -H 'Idempotency-Key: k1' -d '{"item":"book"}'
curl -s http://127.0.0.1:18104/metrics | grep retry_
```

`make run-all` runs the demo, starts the server on port 18104, injects two
`503`s, checks that `GET /call` succeeds in 3 attempts, checks that
`/metrics` counts 2 retries on the client and 2 on the server, and stops
the server. It fails if any step fails.

## Tests

- **Unit** (`*_test.go` in the package): backoff policies and their
  bounds, classification, `Policy.Next` with a fake clock, budgets, hedging,
  the ring, idempotency and versioned stores, metrics format, the HTTP
  handlers and the client with a fake transport.
- **Integration** (`tests/integration`, tag `integration`): the real client
  against the real server on port 0: `Retry-After`, resets, per-try
  timeouts, deadlines, load shedding, three HTTP layers (27x and the
  fixes), hedging over HTTP, Go's hidden transport retry, and the real load
  run.
- **Regression** (`tests/regression`, tag `regression`): the golden files
  for all worked examples and simulations, and one test per bug, named
  after the bug (`TestRegression_ShortRetryAfterShortenedTheBackoff`,
  `TestRegression_BudgetFloatDriftDeniedTheRetryEarned`, ...).
- **Simulation** (`internal/sim`): determinism, the storm and the budget,
  the metastable failure, the herd.

Most tests use injected clocks and seeded random sources, and none asserts a
throughput. A few run on real timers with wide margins (a hedge must beat a
replica that is 2 s slow, a hung try must be cut off within 3 s, a client
must get two calls into a 60 ms deadline) and could fail on a badly
overloaded machine.

## Further reading

- Next lesson here: [Metastable failures](../../scalability/metastable-failures/README.md), when retries keep a system down after the cause is gone, and how to get it back.
- Marc Brooker, "Exponential Backoff And Jitter", AWS Architecture Blog,
  2015, and "Timeouts, retries, and backoff with jitter", Amazon Builders'
  Library.
- Jeffrey Dean and Luiz Andre Barroso, "The Tail at Scale", Communications
  of the ACM, 2013.
- Beyer et al., "Site Reliability Engineering", chapter 22, "Addressing
  Cascading Failures".
- Bronson et al., "Metastable Failures in Distributed Systems", HotOS 2021.
- gRPC, "gRPC Retry Design" (proposal A6) and the service config docs on
  retry throttling and hedging.
- Finagle documentation, "Retries" and `RetryBudget`.
- RFC 9110, HTTP Semantics: idempotent methods (9.2.2) and `Retry-After`
  (10.2.3).
- Stripe, "Designing robust and predictable APIs with idempotency", 2017.
