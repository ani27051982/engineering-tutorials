# Observer (Rust)

**Concept.** Publish/subscribe inside one process. Subscribers register for
a topic on an `EventBus`; `publish(topic, message)` notifies each of them.
Publishers and subscribers know only the bus.

Rules (`fixtures/regression/observer.json`): delivery in subscription order;
duplicate subscribe ignored; unsubscribing a non-subscriber is a no-op;
topics are isolated; each delivery is recorded as `"subscriber:message"`.

**When to use.** One change must trigger several independent reactions
(update UI, send e-mail, write audit log) without the source knowing them.

## Trade-offs

* Pro: loose coupling; subscribers added and removed at run time.
* Con: control flow is implicit (who reacts to what?); a slow handler blocks
  the publisher, since delivery here is synchronous.
* Rust: handlers are `FnMut` closures owned by the bus and `publish` takes
  `&mut self`, so a handler cannot re-enter the bus. Re-entrant publishing
  (a classic infinite-loop source) is a compile error, or a panic at run time
  if the bus itself sits in an `Rc<RefCell<..>>`. Shared state between a handler
  and the outside goes through `Rc<RefCell<..>>`.
* The bus is generic over the message type (`EventBus<M = String>`).

## API

| Item | Meaning |
|---|---|
| `EventBus::<M>::new()` | empty bus |
| `subscribe(subscriber, topic) -> bool` | record-only subscription (false if duplicate) |
| `subscribe_with(subscriber, topic, FnMut(&str, &M))` | subscription with a handler |
| `unsubscribe(subscriber, topic) -> bool` | remove (false if absent) |
| `publish(topic, &M) -> Vec<String>` | deliver; returns `"subscriber:message"` records |
| `subscribers(topic)` | names in delivery order |

## Usage

```rust
use designpatterns::behavioral::observer::EventBus;

let mut bus: EventBus = EventBus::new();
bus.subscribe("billing", "order.created");
bus.subscribe("email", "order.created");
assert_eq!(bus.publish("order.created", &"o1".to_string()), vec!["billing:o1", "email:o1"]);
```

## Common mistakes

* Storing subscribers in a hash set and losing the delivery order.
* Allowing duplicate subscriptions, so one subscriber gets every message twice.
* Removing subscribers while iterating over the same list.
* Forgetting to unsubscribe (in garbage-collected languages this leaks memory).

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example behavioral_observer
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
