# Event Sourcing (Go)

**What it is.** A bank account whose state is never stored. Only its events
are stored, in an append-only `EventStore` with one stream per account:
`AccountOpened`, `MoneyDeposited`, `MoneyWithdrawn`, `AccountClosed`. The
balance is whatever `Replay` gives.

This is the compact pattern lesson.
[`system-design/event-sourcing-cqrs`](../../../../system-design/event-sourcing-cqrs/)
goes further (snapshots, projections, schema changes). Behaviour matches
`fixtures/regression/eventsourcing.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

## How it works

1. `Append(stream, expectedVersion, events)` writes all events or none. If
   the stream is no longer at `expectedVersion` it returns a
   `*ConcurrencyConflictError` (`errors.Is(err, ErrConcurrencyConflict)`):
   optimistic concurrency without locks held across the decision.
2. `AccountService` loads (replays), lets `BankAccount` decide which events
   should happen (`Deposit`, `Withdraw`, `Close` return events and change
   nothing), and appends them with the version it loaded.
3. Rules: no overdraft (the whole balance is fine), nothing on an unknown or
   closed account, positive amounts, closing needs a zero balance. Every rule
   error wraps `ErrAccount` (`ErrUnknownAccount`, `ErrAccountClosed`,
   `ErrInsufficientFunds`, ...).
4. `ReadAll(after)` returns every stream's events in global order, for
   projections and relays. The store is safe for concurrent use.

**When to use it.** The history itself matters (audit, finance), or several
read models must be built or rebuilt from the same facts.

## Trade-offs

* Pro: a complete audit log; new read models from old events.
* Con: current state costs a replay (snapshots help); events are forever, so
  changing their shape needs versioning; cross-account queries need projections.

## API

```go
func NewEventStore() *EventStore
func (s *EventStore) Append(streamID string, expectedVersion int, events []any) (int, error)
func (s *EventStore) ReadStream(streamID string) []RecordedEvent // StreamID, Version, Position, Event; Type()
func (s *EventStore) Version(streamID string) int
func (s *EventStore) ReadAll(afterPosition int) []RecordedEvent
func Replay(accountID string, recorded []RecordedEvent) BankAccount
func (a BankAccount) Deposit(amountCents int) ([]any, error) // also Withdraw, Close
func NewAccountService(store *EventStore) *AccountService
// OpenAccount, Deposit, Withdraw, CloseAccount -> (newVersion int, error); Balance, History, Load
```

## Usage

```go
store := eventsourcing.NewEventStore()
accounts := eventsourcing.NewAccountService(store)
_, _ = accounts.OpenAccount("a1", "ann")
_, _ = accounts.Deposit("a1", 5000)
_, _ = accounts.Withdraw("a1", 1200)
b, _ := accounts.Balance("a1") // 3800
_, err := store.Append("a1", 1, []any{eventsourcing.MoneyDeposited{AmountCents: 100}}) // conflict
```

## Common mistakes

* Storing the balance next to the events and letting the two disagree.
* Appending without the expected version: two writers that both saw 50.00 both withdraw it.
* Validating while replaying: a stored event already happened.
* Editing stored events instead of appending a correcting one.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/eventsourcing/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
