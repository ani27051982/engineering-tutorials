# Patterns

Author: Animesh Kumar Dubey

Ten patterns that keep calls between services safe when the network, a dependency
or a deploy goes wrong. The core lessons use these ideas in passing (the payment
system's idempotency keys, the load balancer's retries); here each one gets a full
lesson that builds it as a working service, breaks it on purpose with crashes,
timeouts, duplicates and overload, and measures in a load test what the pattern
saves. The short, in-process versions of the same patterns are in
[../../designpatterns/](../../designpatterns/README.md); these lessons are the
production-scale versions.

Back to [the system-design index](../README.md).

## Lessons

| Lesson | Language | Summary |
|---|---|---|
| [Saga](saga/README.md) | Java 21 | An order saga by orchestration and by choreography over a faulty bus, with a fenced saga log, partitioned orchestrators and the isolation anomalies a saga allows |
| [Transactional outbox](transactional-outbox/README.md) | Java 21 | Why dual writes lose events, and how polling relays and log tailing publish every committed change at least once, in order, with an inbox absorbing duplicates |
| [Circuit breaker](circuit-breaker/README.md) | Go | Breaker states, count and time windows, fallbacks and shared vs local breakers, measured through an outage at 1, 10 and 100 instances |
| [Retry with backoff](retry-backoff/README.md) | Go | Backoff and jitter, deadlines, retry amplification across layers, hedged requests and retry budgets |
| [Bulkhead](bulkhead/README.md) | Rust | Isolating capacity with pools and per-tenant caps, sizing with Little's law and Erlang B, adaptive limits, cells and shuffle shards |
| [Idempotency keys](idempotency-keys/README.md) | Python 3.12 | A key's full life, concurrent duplicates, a crash at every phase with recovery, and consumer-side dedupe |
| [API gateway](api-gateway/README.md) | Go | Routing, token checks with key rotation, a rate limit shared by several gateway instances, retries, breakers, caching and aggregation |
| [Backend for frontend](backend-for-frontend/README.md) | Node.js 22 | One backend per client type with deadlines, partial responses, request coalescing, batching and read-your-writes tokens |
| [Sidecar](sidecar/README.md) | Rust | A per-pod proxy for identity, config push, retries and ejection, tracing and start-up ordering, and its cost against a node proxy |
| [Strangler fig](strangler-fig/README.md) | Node.js 22 | Moving traffic and data off a monolith step by step: sticky routing, shadow diffs, backfill and CDC, cutover and rollback |

Every lesson has the same three images in `docs/` (`architecture.png`,
`algorithms.png` and `scaling.png`) and serves its metrics at `GET /metrics`.

## Suggested order

1. **Retry with backoff**: the first thing every client does when a call fails, and how
   retries make an outage worse.
2. **Circuit breaker**: stop calling a dependency that is down.
3. **Bulkhead**: keep one slow dependency or noisy tenant from taking all the capacity.
4. **Idempotency keys**: make retries safe for calls with side effects.
5. **Transactional outbox**: publish an event exactly when the database change commits.
6. **Saga**: a business transaction across services, built on the outbox and idempotency.
7. **API gateway**: one entry point that applies routing, auth, limits and the patterns above.
8. **Backend for frontend**: a gateway shaped for one client type.
9. **Sidecar**: the same cross-cutting work moved out of the service into a proxy next to it.
10. **Strangler fig**: replacing a legacy system while it keeps serving traffic.

## How to run

Each lesson is a folder on its own. From the repository root:

```bash
cd system-design/patterns/saga     # or any other lesson folder
make test          # unit, integration and regression tests
make load-test     # the load test with its numbers
make run-all       # every demo, or start the server, check it answers and stop it
```

Each lesson's README has a **How to run** section with its own commands, and
[../README.md](../README.md#running-the-tests) lists the toolchain each language needs.

## Related core lessons

* [Rate limiting](../rate-limiting/README.md) and [Load balancing](../load-balancing/README.md):
  the request path the gateway, breaker and retry lessons sit on.
* [Payment system](../payment-system/README.md): idempotency keys, a checkout saga and an
  outbox in one case study.
* [Event sourcing + CQRS](../event-sourcing-cqrs/README.md) and
  [Message queue](../message-queue/README.md): the event log and broker under the saga and
  the outbox.
