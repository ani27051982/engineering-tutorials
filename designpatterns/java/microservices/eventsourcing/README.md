# Event Sourcing

Package `microservices.eventsourcing` · tests: `tests/unit/microservices/eventsourcing/`, plus the integration and regression suites. Behaviour matches `fixtures/regression/eventsourcing.json`; the exact rules are in `designpatterns/contracts/microservices_data.md`.

This is the compact pattern lesson. [`system-design/event-sourcing-cqrs`](../../../../system-design/event-sourcing-cqrs/) goes further (snapshots, projections, schema changes).

## How to run

`AccountService.java` has a `main` that runs this lesson on a small example and prints one line per step: an account's state is never stored, only its events (opened, deposited, withdrawn, closed); the balance is rebuilt by replaying them. Shows the history, a rejected overdraft that appends nothing, an append with a stale expected version failing with a concurrency conflict, closing only an empty account, and the closed account refusing work.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.eventsourcing.AccountService
# or without make:
mvn -q compile && java -cp target/classes microservices.eventsourcing.AccountService
```

## Concept
A bank account's state is never stored. Only its events are, in an append-only `EventStore` with one stream per account: `AccountOpened`, `MoneyDeposited`, `MoneyWithdrawn`, `AccountClosed`. The balance is whatever `BankAccount.replay` gives.

## How it works
- `EventStore.append(stream, expectedVersion, events)` writes all events or none. If the stream's version is not `expectedVersion`, someone else appended since the caller read it and the append throws `ConcurrencyConflictException` (optimistic concurrency, no locks).
- `AccountService` loads (replays the stream), lets `BankAccount` decide which events should happen (`deposit`, `withdraw`, `close` return events and change nothing), and appends them with the version it loaded.
- Rules: no overdraft (withdrawing the whole balance is fine), no commands on an unknown or closed account, positive amounts only, closing needs a zero balance. All throw `AccountException`.
- `readAll(afterPosition)` returns every stream's events in global order: what a projection or a relay subscribes to.

## When to use it
- The history itself matters (audit trails, finance, "how did we get here?").
- Several read models must be built, or rebuilt, from the same facts.

## Trade-offs
| Pro | Con |
|---|---|
| Complete audit log for free | Current state costs a replay (snapshots help) |
| New read models can be built from old events | Events are forever: changing their shape needs versioning |
| Optimistic concurrency without locks | Querying across aggregates needs projections (CQRS) |

## API
| Member | Meaning |
|---|---|
| `EventStore<E>()` | `append(streamId, expectedVersion, events)` → new version, `readStream(streamId)`, `version(streamId)` (0 if unknown), `readAll(afterPosition)` |
| `RecordedEvent<E>` | record `(streamId, version, position, event)`; `type()` is the event's simple class name |
| `AccountEvent` | sealed: `AccountOpened(owner)`, `MoneyDeposited(amountCents)`, `MoneyWithdrawn(amountCents)`, `AccountClosed()` |
| `BankAccount` | record `(accountId, owner, balanceCents, open, version)`; `replay(id, recorded)`, decisions `deposit`, `withdraw`, `close` |
| `AccountService(store)` | `openAccount`, `deposit`, `withdraw`, `closeAccount` → new version; `balance`, `history`, `load` |
| Exceptions | `ConcurrencyConflictException(streamId, expected, actual)`, `AccountException`; `IllegalArgumentException` for an empty append |

## Usage
```java
EventStore<AccountEvent> store = new EventStore<>();
AccountService accounts = new AccountService(store);
accounts.openAccount("a1", "ann");
accounts.deposit("a1", 5_000);
accounts.withdraw("a1", 1_200);
assertEquals(3_800, accounts.balance("a1"));
assertThrows(ConcurrencyConflictException.class,
        () -> store.append("a1", 1, List.of(new MoneyDeposited(100)))); // stale version
```

## Common mistakes
- Storing the balance next to the events "for speed" and letting the two disagree.
- Appending without the expected version: two writers that both saw 50.00 can both withdraw it.
- Validating while replaying: an event that is stored already happened and must always apply.
- Editing or deleting stored events instead of appending a correcting one.
