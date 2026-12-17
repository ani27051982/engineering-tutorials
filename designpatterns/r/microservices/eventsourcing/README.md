# Event Sourcing (R)

This is the compact pattern lesson.
[`system-design/event-sourcing-cqrs`](../../../../system-design/event-sourcing-cqrs/) goes
further (snapshots, projections, schema changes).

**What it is.** A bank account's state is never stored. Only its events are, in an
append-only `EventStore` with one stream per account: `account_opened(owner)`,
`money_deposited(amount_cents)`, `money_withdrawn(amount_cents)`, `account_closed()`
(lists whose `type` is `"AccountOpened"` and so on). The balance is whatever replaying
the stream gives.

Behaviour matches `fixtures/regression/eventsourcing.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

## How it works

* `store$append(stream, expected_version, events)` writes all events or none. If the
  stream's version is not `expected_version`, someone appended since the caller read it and
  the append signals `concurrency_conflict_error` with `stream_id`, `expected` and `actual`
  fields (optimistic concurrency, no locks).
* `AccountService` loads (`BankAccount$new(id, recorded)` replays the stream), lets the
  account decide which events should happen (`deposit()`, `withdraw()`, `close()` return
  events and change nothing), and appends them with the version it loaded.
* Rules: no overdraft (withdrawing the whole balance is fine), no commands on an unknown
  or closed account, positive amounts only, closing needs a zero balance. Each signals a
  condition of class `account_error` plus `unknown_account_error`, `account_closed_error`,
  `account_exists_error`, `invalid_amount_error`, `insufficient_funds_error` or
  `non_zero_balance_error`.
* `read_all(after_position)` returns every stream's events in global order: what a
  projection or a relay subscribes to. Any list can be an event, so other aggregates reuse
  the store.

## Trade-offs

| Pros | Cons |
|---|---|
| Complete audit log | Current state costs a replay (snapshots help) |
| New read models from old events | Events are forever: changing their shape needs versioning |
| Optimistic concurrency without locks | Cross-aggregate queries need projections (CQRS) |

## API

| Name | Purpose |
|---|---|
| `EventStore$new()`: `append(stream_id, expected_version, events)`, `read_stream(stream_id)`, `read_all(after_position = 0)`, `version(stream_id)` | Store; stored events are `list(stream_id, version, position, event)` |
| `account_opened()`, `money_deposited()`, `money_withdrawn()`, `account_closed()` | Event constructors |
| `BankAccount$new(account_id, recorded)`: fields `account_id`, `owner`, `balance_cents`, `is_open`, `version`; decisions `deposit()`, `withdraw()`, `close()` | Aggregate |
| `AccountService$new(store)`: `open_account()`, `deposit()`, `withdraw()`, `close_account()` (return the new version), `balance()`, `history()`, `load()` | Application service |

## Usage

```r
store <- EventStore$new()
accounts <- AccountService$new(store)
accounts$open_account("a1", "ann")
accounts$deposit("a1", 5000)
accounts$withdraw("a1", 1200)
accounts$balance("a1") # 3800
tryCatch(store$append("a1", 1, list(money_deposited(100))),
         concurrency_conflict_error = function(e) c(e$expected, e$actual)) # 1 3
```

## Common mistakes

* Storing the balance next to the events "for speed" and letting the two disagree.
* Appending without the expected version: two writers that both saw 50.00 can both
  withdraw it.
* Validating while replaying: a stored event already happened and must apply.
* Editing or deleting stored events instead of appending a correcting one.

## How to run

`eventsourcing.R` ends with a demo that exercises this lesson and prints each step; it
sits in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as
a script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/eventsourcing/eventsourcing.R
```
