# Event Sourcing (Node.js)

**What it is.** A bank account whose state is never stored. Only its events are
stored, in an append-only `EventStore` with one stream per account:
`AccountOpened`, `MoneyDeposited`, `MoneyWithdrawn`, `AccountClosed`. The
balance is whatever `BankAccount.replay` gives.

This is the compact pattern lesson.
[`system-design/event-sourcing-cqrs`](../../../../system-design/event-sourcing-cqrs/)
goes further (snapshots, projections, schema changes). Behaviour matches
`fixtures/regression/eventsourcing.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

**How it works.** `store.append(stream, expectedVersion, events)` writes all
events or none; if the stream is no longer at `expectedVersion` it throws
`ConcurrencyConflictError` (optimistic concurrency, no locks). `AccountService`
loads (replays), lets `BankAccount` decide which events should happen
(`deposit`, `withdraw`, `close` return events and change nothing), and appends
them with the version it loaded. Rules: no overdraft (the whole balance is
fine), nothing on an unknown or closed account, positive amounts, closing
needs a zero balance; all throw `AccountError`. `readAll(after)` returns every
stream's events in global order, for projections and relays.

**When to use it.** The history itself matters (audit, finance), or several
read models must be built or rebuilt from the same facts.

## Trade-offs

- **Pro:** a complete audit log; new read models from old events; locking-free concurrency.
- **Con:** current state costs a replay (snapshots help).
- **Con:** events are forever, so changing their shape needs versioning.
- **Con:** queries across accounts need projections (CQRS).

## API

| Member | Description |
|---|---|
| `new EventStore()` | `append(streamId, expectedVersion, events)` → new version, `readStream(id)`, `version(id)` (0 if unknown), `readAll(afterPosition)` |
| `RecordedEvent` | `{ streamId, version, position, event }`; `type` is the event's class name |
| Events | `AccountOpened(owner)`, `MoneyDeposited(amountCents)`, `MoneyWithdrawn(amountCents)`, `AccountClosed()` |
| `BankAccount` | `{ accountId, owner, balanceCents, isOpen, version }`; `BankAccount.replay(id, recorded)`; decisions `deposit`, `withdraw`, `close` |
| `new AccountService(store)` | `openAccount`, `deposit`, `withdraw`, `closeAccount` → new version; `balance`, `history`, `load` |
| Errors | `ConcurrencyConflictError` (`streamId`, `expected`, `actual`), `AccountError`; `RangeError` for an empty append |

## Usage

```js
const store = new EventStore();
const accounts = new AccountService(store);
accounts.openAccount('a1', 'ann');
accounts.deposit('a1', 5000);
accounts.withdraw('a1', 1200);
accounts.balance('a1'); // 3800
store.append('a1', 1, [new MoneyDeposited(100)]); // throws ConcurrencyConflictError
```

## Common mistakes

- Storing the balance next to the events and letting the two disagree.
- Appending without the expected version: two writers that both saw 50.00 both withdraw it.
- Validating while replaying: a stored event already happened.
- Editing stored events instead of appending a correcting one.

## How to run

`event-sourcing.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/eventsourcing/event-sourcing.js
```
