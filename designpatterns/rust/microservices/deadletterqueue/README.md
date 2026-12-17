# Dead Letter Queue (Rust)

**Concept.** A *poison message* can never be processed as it is (bad data, a
product that does not exist, a bug). Retrying it forever wastes work and, in
an ordered queue, blocks everything behind it. `RetryingConsumer` gives each
message at most `max_attempts` deliveries; a failed message goes back to the
**tail** of the `WorkQueue`, so the messages behind it keep flowing. When the
last attempt fails, the message moves to the `DeadLetterQueue` with the error
and the attempt count. Once the cause is fixed, `redrive` puts the messages
back with a fresh attempt budget.

```text
WorkQueue --> RetryingConsumer --ok--> acked
   ^                |
   +---- retry -----+--- last attempt failed ---> DeadLetterQueue --redrive--+
   +--------------------------------------------------------------------------+
```

Behaviour matches `fixtures/regression/deadletterqueue.json`; the exact rules
are in `designpatterns/contracts/microservices_data.md`.

As with `OutboxRelay::run_once`, the consumer does not own the queues: they
are passed to `process_next` and `drain`, so the caller can publish, inspect
and redrive between calls. A real broker also waits between attempts; here
everything is synchronous.

**When to use.** Any queue consumer that can meet a message it cannot
process, which in practice is every one.

## Trade-offs

* Pro: one bad message cannot stall a queue or burn CPU forever; the failures
  are kept with their reasons for a human to look at.
* Con: retrying at the tail gives up strict ordering; someone must watch the
  DLQ (an alert on its depth) or messages are silently parked forever.

## API

| Item | Meaning |
|---|---|
| `RetryingConsumer::new(handler, max_attempts)` | `Err(InvalidMaxAttempts)` if 0; the handler is any `FnMut(&QueueMessage) -> Result<(), String>` |
| `process_next(&mut queue, &mut dlq) -> Option<Delivery>`, `drain(..) -> Vec<Delivery>`, `acked()` | delivering |
| `Delivery { message_id, outcome, attempt }`, `Outcome::{Acked, Retried, DeadLettered}` (`as_str`) | what happened |
| `WorkQueue::{new, publish, depth, take, requeue}`, `QueueMessage { message_id, body, attempts }` | the queue |
| `DeadLetterQueue::{new, add, entries, size, redrive}`, `DeadLetter { message_id, body, reason, attempts }` | parked messages |

## Usage

```rust
use designpatterns::microservices::deadletterqueue::*;

let (mut queue, mut dlq) = (WorkQueue::new(), DeadLetterQueue::new());
let mut consumer = RetryingConsumer::new(
    |m: &QueueMessage| if m.body == "poison" { Err("cannot process poison".to_string()) } else { Ok(()) },
    3,
)?;
queue.publish("m1", "poison");
queue.publish("m2", "hello");
consumer.drain(&mut queue, &mut dlq);
assert_eq!(consumer.acked(), ["m2"]);
assert_eq!(dlq.entries()[0].attempts, 3);
```

## Common mistakes

* Retrying the head message in place, so one poison message blocks the queue.
* Redriving without fixing the cause, or with the old attempt count (the
  message dies again on its first try).
* No alert on the DLQ, so it fills up unnoticed.
* Dead-lettering transient failures after one attempt.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_deadletterqueue
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
