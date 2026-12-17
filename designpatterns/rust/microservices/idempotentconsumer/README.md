# Idempotent Consumer (Rust)

**Concept.** Brokers deliver *at least once*, so the same message can arrive
twice. `IdempotentMessageConsumer` remembers the ids it has processed and
skips a message whose id it already knows. Two details make or break it:

1. **Same transaction.** The handler writes through a `ConsumerTransaction`;
   its writes and the message id are committed together, only if the handler
   returns `Ok`. A failed handler leaves no write behind and no id recorded,
   so the redelivery is processed. `RecordFirstConsumer` (DO NOT COPY)
   records the id first: when the effect then fails, the redelivery is
   skipped and the effect is lost.
2. **Bounded memory.** Ids are forgotten `retention_ms` after they were
   processed, measured on an injected `Clock` (`ManualClock` in tests, from
   `../circuitbreaker`). An id exactly `retention_ms` old is forgotten, and a
   duplicate does not refresh the time. The window must be longer than the
   broker's longest redelivery delay.

Behaviour matches `fixtures/regression/idempotentconsumer.json`; the exact
rules are in `designpatterns/contracts/microservices_data.md`. (The outbox
module's `IdempotentConsumer` is the minimal version without these two.)

**When to use.** Any consumer of an at-least-once channel whose effect must
not happen twice (charging, emailing, stock changes).

## Trade-offs

* Pro: duplicates are harmless; works with any broker.
* Con: needs storage for the ids, in the same database as the effect; a
  duplicate later than the retention window is processed again.
* Effects outside the database (an email, a call to another service) cannot
  join the transaction; make them idempotent too, e.g. with an idempotency key.

## API

| Item | Meaning |
|---|---|
| `IdempotentMessageConsumer::new(handler, clock, retention_ms)` | `Err(InvalidRetention)` if `retention_ms` is 0 |
| `handle(&Message) -> Result<bool, String>` | `Ok(true)` processed, `Ok(false)` duplicate, `Err` the handler's reason |
| `value(key)`, `remembered()`, `duplicates()` | committed state, ids kept, duplicates skipped |
| `Message { message_id, body }`, `ConsumerTransaction::{get, put}` | message and staged writes |
| `RecordFirstConsumer::{new, handle, value}` | the bug, kept for comparison |

The handler is any `FnMut(&Message, &mut ConsumerTransaction) -> Result<(), String>`.

## Usage

```rust
use designpatterns::microservices::circuitbreaker::ManualClock;
use designpatterns::microservices::idempotentconsumer::*;

let mut billing = IdempotentMessageConsumer::new(
    |m: &Message, tx: &mut ConsumerTransaction| {
        let amount: i64 = m.body.parse().map_err(|_| "bad amount".to_string())?;
        tx.put("acct", tx.get("acct") + amount);
        Ok(())
    },
    ManualClock::new(0),
    60_000,
)?;
assert_eq!(billing.handle(&Message::new("m1", "500")), Ok(true));
assert_eq!(billing.handle(&Message::new("m1", "500")), Ok(false));
assert_eq!(billing.value("acct"), 500);
```

## Common mistakes

* Recording the id before the effect, or in a separate transaction after it.
* Keeping ids forever (memory grows without bound) or for less than the
  redelivery window.
* De-duplicating on the body instead of a message id: two equal payments are
  not a duplicate.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_idempotentconsumer
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
