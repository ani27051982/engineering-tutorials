# Idempotent Consumer

Package `microservices.idempotentconsumer` · tests: `tests/unit/microservices/idempotentconsumer/`, plus the integration and regression suites. Behaviour matches `fixtures/regression/idempotentconsumer.json`; the exact rules are in `designpatterns/contracts/microservices_data.md`.

## How to run

`IdempotentMessageConsumer.java` has a `main` that runs this lesson on a small example and prints one line per step: a redelivered message id is recognised and skipped, a failing handler records neither the effect nor the id (so the retry still works), and ids are forgotten after the retention window. The record-first variant shows the bug this ordering prevents: a failure after recording the id loses the effect for good.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.idempotentconsumer.IdempotentMessageConsumer
# or without make:
mvn -q compile && java -cp target/classes microservices.idempotentconsumer.IdempotentMessageConsumer
```

## Concept
Brokers deliver *at least once*, so the same message can arrive twice. `IdempotentMessageConsumer` remembers the ids it has processed and skips a known id, so a billing handler charges each message once. (The outbox lesson has a minimal de-duplicating consumer; this lesson adds the transaction and the retention window.)

## How it works
- The handler writes through a `ConsumerTransaction`. On success the writes and the message id are committed together; if the handler throws, every write is discarded, the id is **not** recorded and the exception propagates, so a redelivery tries again.
- `RecordFirstConsumer` shows the bug this prevents: it records the id before running the handler, the handler fails, and the redelivery is skipped. The effect is lost for good.
- Memory stays bounded: an id is forgotten `retentionMs` after it was processed, measured on an injected clock (exactly `retentionMs` old is forgotten). The window must be longer than the broker's longest redelivery delay, because a duplicate arriving later is processed again.

## When to use it
- Any consumer of an at-least-once broker whose side effect is not naturally idempotent (charging, emailing, incrementing).
- Retried HTTP requests carrying an idempotency key.

## Trade-offs
| Pro | Con |
|---|---|
| Effectively-once processing on an at-least-once broker | Needs storage for processed ids, in the same database as the effect |
| Retries become safe | A retention window trades memory for a (documented) risk of late duplicates |
| Simple to test with an injected clock | Ids must be stable across redeliveries (chosen by the sender) |

## API
| Member | Meaning |
|---|---|
| `Message` | record `(messageId, body)` |
| `MessageHandler` | `handle(Message, ConsumerTransaction)`; throw to fail |
| `ConsumerTransaction` | `get(key)` (0 if absent), `put(key, value)` |
| `IdempotentMessageConsumer(handler, LongSupplier clock, retentionMs)` | `handle(message)` → `true` if processed, `false` for a duplicate; `value(key)`, `remembered()`, `duplicates()`; `retentionMs <= 0` throws |
| `RecordFirstConsumer(handler)` | the bug, kept for comparison |

## Usage
```java
AtomicLong now = new AtomicLong();
IdempotentMessageConsumer billing = new IdempotentMessageConsumer((m, tx) -> {
    String[] p = m.body().split(":");
    tx.put(p[0], tx.get(p[0]) + Long.parseLong(p[1]));
}, now::get, 60_000);
billing.handle(new Message("m1", "acct-1:500"));
billing.handle(new Message("m1", "acct-1:500")); // duplicate: false
assertEquals(500, billing.value("acct-1"));
```

## Common mistakes
- Recording the id before the effect (the effect is lost when it fails) or after it in a separate step (a crash in between processes twice).
- Keeping ids forever: the table grows without bound.
- A retention window shorter than the broker's redelivery delay.
- De-duplicating on the message body instead of a sender-chosen id: two genuine identical payments look like one.
