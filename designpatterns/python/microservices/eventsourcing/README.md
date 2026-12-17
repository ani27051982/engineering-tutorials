# Event Sourcing

**Store the events that happened, never the current state. Rebuild the state
by replaying them, and append with the version you read (optimistic
concurrency).**

```text
stream "a1":  v1 AccountOpened(ann)  v2 MoneyDeposited(5000)  v3 MoneyWithdrawn(1200)
replay   ->   BankAccount(balance 3800, open, version 3)
append("a1", expected_version 3, [MoneyDeposited(100)]) -> 4
append("a1", expected_version 2, [...])                 -> ConcurrencyConflictError
```

This is the compact pattern lesson. The repository's
[`system-design/event-sourcing-cqrs`](../../../../system-design/event-sourcing-cqrs/)
goes further: snapshots, projections, an HTTP API and persistence.

Behaviour matches `fixtures/regression/eventsourcing.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

## The problem it solves

A `balance` column answers "how much now?" but not "how did we get here?":
every update destroys the old value. Event sourcing keeps the whole history
(an audit log for free), can rebuild any past state, and lets new read models
be built from old data later.

## How it works

- `EventStore` keeps one append-only stream per account. `version(stream)` is
  the number of events in it (0 for a new stream). Each stored event gets its
  stream version and a global position; `read_all(after)` is what a projector
  or relay subscribes to.
- `append(stream, expected_version, events)` fails with
  `ConcurrencyConflictError` if the stream is not at `expected_version`, and
  then writes nothing; otherwise it adds all events at once.
- `BankAccount.replay` folds the events into the current state. Applying an
  event never validates: it already happened.
- Decisions (`deposit`, `withdraw`, `close` on `BankAccount`) check the rules
  and *return* the new events: amount > 0, no overdraft (withdrawing the whole
  balance is fine), nothing on an unknown or closed account, close only at
  balance 0. Otherwise they raise `AccountError`.
- `AccountService` does load, decide, append with the loaded version. If
  another writer appended in between, the append conflicts and the caller
  reloads and retries, so nobody overdraws with a stale balance.

## When to use

- The history matters: money, inventory, audit and compliance.
- You need temporal queries ("what was the balance on 1 March?") or new read
  models built from old data.
- Usually together with CQRS (`../cqrs`): the events feed the read models.

## Trade-offs

- Pro: complete audit trail, no lost updates, debugging by replay, and events
  are a natural way to integrate other services.
- Con: long streams replay slowly (production systems add snapshots); events
  are kept forever, so changing their shape needs versioning ("upcasting").
- Con: queries across accounts need projections; the event store cannot
  answer "all accounts with a balance over 100".

## API

| Member | Meaning |
|---|---|
| `EventStore()` | `append(stream_id, expected_version, events) -> int`, `read_stream(stream_id)`, `version(stream_id) -> int`, `read_all(after_position=0)` |
| `RecordedEvent` | `(stream_id, version, position, event)`; `.type` is the event class name |
| `AccountOpened(owner)`, `MoneyDeposited(amount_cents)`, `MoneyWithdrawn(amount_cents)`, `AccountClosed()` | The events (frozen dataclasses) |
| `BankAccount` | `BankAccount.replay(account_id, recorded)`; fields `owner`, `balance_cents`, `is_open`, `version`; decisions `deposit`, `withdraw`, `close` return events |
| `AccountService(store)` | `open_account(id, owner)`, `deposit(id, amount)`, `withdraw(id, amount)`, `close_account(id)` -> new version; `balance(id)`, `history(id)`, `load(id)` |
| Errors | `ConcurrencyConflictError(stream_id, expected, actual)`, `AccountError`; `ValueError` for an empty append |

## Usage

```python
import pytest
from microservices.eventsourcing import AccountService, ConcurrencyConflictError, EventStore

store = EventStore()
accounts = AccountService(store)
accounts.open_account("a1", "ann")
accounts.deposit("a1", 5000)
mine, theirs = accounts.load("a1"), accounts.load("a1")  # two concurrent requests
store.append("a1", mine.version, mine.withdraw(5000))
with pytest.raises(ConcurrencyConflictError):
    store.append("a1", theirs.version, theirs.withdraw(5000))
assert accounts.balance("a1") == 0
assert accounts.history("a1") == ["AccountOpened", "MoneyDeposited", "MoneyWithdrawn"]
```

## Common mistakes

- Appending without the expected version: two concurrent withdrawals both pass
  the balance check.
- Validating while replaying; old events must always replay, even if today's
  rules would reject them.
- Storing the current state "as well" and letting the two disagree.
- Writing a batch event by event, so a failure half-way leaves part of it.

## How to run

The `main()` at the end of [bank_account.py](bank_account.py) is a runnable
demo (an account whose state is replayed from its events, plus business rules
and a version conflict); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.eventsourcing.bank_account
```
