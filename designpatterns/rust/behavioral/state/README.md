# State (Rust)

**Concept.** An object changes behaviour when its internal state changes, by
delegating to a state object. Each order state (`New`, `Paid`, `Shipped`,
`Delivered`, `Cancelled`) is its own type implementing `OrderState`, and
overrides only the transitions it allows; the trait's default methods reject
everything else.

```
NEW --pay--> PAID --ship--> SHIPPED --deliver--> DELIVERED
 |            |
 +--cancel----+--cancel--> CANCELLED
```

An invalid (or unknown) event returns `TransitionError` and leaves the state
unchanged (`fixtures/regression/state.json`).

**When to use.** Behaviour depends heavily on a state, with many states and
events, and a growing `match (state, event)` is becoming hard to maintain.

## Trade-offs

* Pro: each state's rules are in one place; adding a state does not touch the others.
* Con: more types; the full transition table is spread over several impls.
* Rust: for a small closed set, `enum` + `match` is often clearer and the
  compiler checks exhaustiveness. Typestate (`Order<Paid>`) can even make
  illegal transitions compile errors, at the cost of run-time flexibility.

## API

| Item | Meaning |
|---|---|
| `Order::new()` | starts in `NEW` |
| `pay()`, `ship()`, `deliver()`, `cancel()` | events, each `Result<OrderStatus, TransitionError>` |
| `handle(event: &str)` | dispatch by name |
| `status() -> OrderStatus` | current status (`as_str()` gives `"PAID"` etc.) |
| `restore(OrderStatus)` | **undo only**: memento restore, bypasses the rules |
| `trait OrderState` | the state interface |

## Usage

```rust
use designpatterns::behavioral::state::{Order, OrderStatus};

let mut order = Order::new();
order.pay()?;
assert!(order.deliver().is_err());          // must ship first
assert_eq!(order.status(), OrderStatus::Paid);
```

## Common mistakes

* Assigning the new state before validating the event (an error then leaves a broken state).
* Putting the transition table back into the context as a `match`, defeating the pattern.
* Treating terminal states as accepting events silently instead of rejecting them.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example behavioral_state
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
