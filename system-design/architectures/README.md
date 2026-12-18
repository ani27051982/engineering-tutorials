# Architectures

Author: Animesh Kumar Dubey

Five ways to shape a whole system. Each lesson builds the same kind of business
logic in one architectural style, then puts it under failures and load so the
trade-offs show up as numbers: network hops and latency, how far a failure
spreads, what consistency each style gives, and what it costs to run and change.
The goal is to know when each style fits, not to pick a favourite.

Back to [the system-design index](../README.md).

## Lessons

| Lesson | Language | Summary |
|---|---|---|
| [Event-driven](event-driven/README.md) | Node.js 22 | Services that react to events: thin vs fat events, schema evolution, ordering and dedupe, choreography vs orchestration |
| [Microservices vs modular monolith](microservices-vs-modular-monolith/README.md) | Java 21 | One order domain built both ways and compared on latency, failure modes, consistency and the cost of change |
| [Hexagonal architecture](hexagonal/README.md) | Python 3.12 | A core with ports and swappable adapters, tested by one contract suite, with an outbox and an anti-corruption layer |
| [Serverless](serverless/README.md) | Node.js 22 | Functions on demand: cold starts, concurrency limits, async retries, database connections and cost against a container fleet |
| [Multi-region active-active](multi-region-active-active/README.md) | Rust | Serving writes in several regions: conflict handling, global uniqueness, session guarantees and regional failover |

Every lesson has the same three images in `docs/` (`architecture.png`,
`algorithms.png` and `scaling.png`) and serves its metrics at `GET /metrics`.

## Suggested order

1. **Microservices vs modular monolith**: the first choice for any system, made with numbers.
2. **Hexagonal architecture**: keeping the business logic independent of its adapters,
   whichever way the system is split.
3. **Event-driven**: connecting services with events instead of calls.
4. **Serverless**: the same services run as functions.
5. **Multi-region active-active**: the whole system in several regions at once.

## How to run

Each lesson is a folder on its own. From the repository root:

```bash
cd system-design/architectures/event-driven     # or any other lesson folder
make test          # unit, integration and regression tests
make load-test     # the load test with its numbers
make run-all       # every demo, or start the server, check it answers and stop it
```

Each lesson's README has a **How to run** section with its own commands, and
[../README.md](../README.md#running-the-tests) lists the toolchain each language needs.

## Related core lessons

* [Event sourcing + CQRS](../event-sourcing-cqrs/README.md) and
  [Message queue](../message-queue/README.md): the event log and broker under an
  event-driven system.
* [Distributed key-value store](../distributed-kv-store/README.md): quorums, vector clocks
  and anti-entropy, used again across regions.
* [Leader election](../leader-election/README.md) and
  [Unique ID generator](../unique-id-generator/README.md): leases, fencing and IDs that stay
  unique across datacenters.
* The [Patterns](../patterns/README.md) section: sagas, the outbox, breakers and the strangler fig.
