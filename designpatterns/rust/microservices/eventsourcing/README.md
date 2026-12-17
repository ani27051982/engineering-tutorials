# Event Sourcing (Rust)

This is the compact pattern lesson.
[`system-design/event-sourcing-cqrs`](../../../../system-design/event-sourcing-cqrs/)
goes further (snapshots, projections, schema changes).

**Concept.** A bank account's state is never stored. Only its events are, in
an append-only `EventStore` with one stream per account: `AccountOpened`,
`MoneyDeposited`, `MoneyWithdrawn`, `AccountClosed`. The balance is whatever
`BankAccount::replay` gives.

Behaviour matches `fixtures/regression/eventsourcing.json`; the exact rules
are in `designpatterns/contracts/microservices_data.md`.

* `EventStore::append(stream, expected_version, events)` writes all events or
  none. If the stream's version is not `expected_version`, someone appended
  since the caller read it and the result is
  `EventStoreError::ConcurrencyConflict { expected, actual, .. }`
  (optimistic concurrency, no locks).
* `AccountService` loads (replays the stream), lets `BankAccount` decide which
  events should happen (`deposit`, `withdraw`, `close` return
  `Vec<AccountEvent>` and change nothing), and appends them with the version
  it loaded.
* Rules: no overdraft (withdrawing the whole balance is fine), no commands on
  an unknown or closed account, positive amounts only, closing needs a zero
  balance. All are `AccountError` variants.
* `read_all(after_position)` returns every stream's events in global order:
  what a projection or a relay subscribes to.

`EventStore<E>` is generic over the event type, so other aggregates (the
integration tests store `OrderPlaced` events) reuse it.

**When to use.** The history itself matters (audit, finance), or several read
models must be built or rebuilt from the same facts.

## Trade-offs

* Pro: a complete audit log; new read models from old events; optimistic
  concurrency without locks.
* Con: current state costs a replay (snapshots help); events are forever, so
  changing their shape needs versioning; cross-aggregate queries need
  projections (CQRS, `../cqrs`).

## API

| Item | Meaning |
|---|---|
| `EventStore::<E>::{new, append, read_stream, read_all, version}` | the store; `version` is 0 for an unknown stream |
| `RecordedEvent { stream_id, version, position, event }` | a stored event |
| `EventStoreError::{ConcurrencyConflict { stream_id, expected, actual }, EmptyAppend}` | store errors |
| `AccountEvent::{AccountOpened { owner }, MoneyDeposited { amount_cents }, MoneyWithdrawn { amount_cents }, AccountClosed}` (`type_name`) | the events |
| `BankAccount { account_id, owner, balance_cents, is_open, version }` | `replay`, decisions `deposit`, `withdraw`, `close` |
| `AccountService::{new, open_account, deposit, withdraw, close_account, balance, history, load, store, store_mut}` | commands return the new version |
| `AccountError` | `UnknownAccount`, `AccountClosed`, `AccountExists`, `InvalidAmount`, `InsufficientFunds { .. }`, `NonZeroBalance`, `Store(EventStoreError)` |

## Usage

```rust
use designpatterns::microservices::eventsourcing::*;

let mut accounts = AccountService::new(EventStore::new());
accounts.open_account("a1", "ann")?;
accounts.deposit("a1", 5_000)?;
accounts.withdraw("a1", 1_200)?;
assert_eq!(accounts.balance("a1"), Ok(3_800));
let stale = accounts.store_mut().append("a1", 1, vec![AccountEvent::MoneyDeposited { amount_cents: 100 }]);
assert!(matches!(stale, Err(EventStoreError::ConcurrencyConflict { .. })));
```

## Common mistakes

* Storing the balance next to the events "for speed" and letting the two
  disagree.
* Appending without the expected version: two writers that both saw 50.00 can
  both withdraw it.
* Validating while replaying: a stored event already happened and must apply.
* Editing or deleting stored events instead of appending a correcting one.

## How to run

Run this lesson's demo, which builds the pattern on a small example and
prints each step, from the Rust folder:

```bash
cd designpatterns/rust
cargo run --example microservices_eventsourcing
```

Rust can't put `main` in a library file, so the demo is
[`demo.rs`](demo.rs) next to the lesson, registered as an `[[example]]`
in `Cargo.toml`.
