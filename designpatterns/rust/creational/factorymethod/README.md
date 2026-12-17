# Factory Method (Rust)

**Concept.** Callers ask for "a notifier for channel X" and receive a
`Box<dyn Notifier>`. The concrete type (`EmailNotifier`, `SmsNotifier`,
`PushNotifier`) is chosen by the factory, so calling code never names it.

**When to use.** The concrete type depends on run-time data (a config value,
a user preference), or you want to add new variants without touching callers.

## Trade-offs

* Pro: callers depend on a trait, not on concrete types; new channels plug in
  through `register` (open for extension, closed for modification).
* Con: one more indirection and a heap allocation (`Box<dyn ...>`); errors
  move from compile time ("no such type") to run time ("unknown channel").
* Rust alternative: when the set is fixed and known at compile time, an
  `enum Channel` plus `match` is simpler and exhaustively checked.

## API

| Item | Meaning |
|---|---|
| `trait Notifier { channel(), send(to, message) -> String }` | the product interface |
| `NotificationFactory::new()` | factory with email, sms, push |
| `create(&self, channel) -> Result<Box<dyn Notifier>, FactoryError>` | the factory method (case-insensitive) |
| `register(&mut self, channel, fn() -> Box<dyn Notifier>)` | add a channel at run time |
| `channels()` | registered names, sorted |

Receipts look like `[EMAIL] to=ann message=hi`.

## Usage

```rust
use designpatterns::creational::factorymethod::NotificationFactory;

let factory = NotificationFactory::new();
let notifier = factory.create("push")?;
println!("{}", notifier.send("device-1", "Your order shipped"));
```

## Common mistakes

* Returning a default notifier for an unknown channel instead of an error: typos then silently send the wrong way.
* A giant `match` duplicated in several places instead of one factory.
* Leaking the concrete type back out (`downcast`) and defeating the point.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example creational_factorymethod
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
