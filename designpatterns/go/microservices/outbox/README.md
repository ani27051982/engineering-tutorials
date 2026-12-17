# Transactional Outbox (Go)

**What it is.** A way to save data and publish an event about it without
losing either. The order row and an outbox row (the event) are written in one
local transaction. A separate relay publishes pending outbox rows and marks
them sent. Consumers de-duplicate by event id.

**Why.** "Write to the database, then publish to the broker" can crash in
between: the order exists but nobody hears about it, or the event goes out
for an order that was rolled back.

## Pieces

1. `Store.WithTx` / `Store.PlaceOrder`: order + event commit atomically; a
   failing write (see `InjectFault`) rolls both back.
2. `Relay.RunOnce`: publishes pending events in insertion order, marks each
   sent after a successful publish, stops at the first failure so order is
   kept. The failed event stays pending for the next run.
3. `IdempotentConsumer`: delivery is at-least-once (a crash after publish but
   before mark-sent re-publishes), so consumers remember processed ids.

## Trade-offs

* Pro: no distributed transaction; the database is the source of truth.
* Con: events are delayed by the relay interval; the outbox table needs
  cleaning; consumers must be idempotent.
* Stopping at the first failure preserves order but one poisoned event blocks
  the rest; real systems add a retry limit and a dead-letter table.

## API

```go
func NewStore() *Store
func (s *Store) WithTx(fn func(tx *Tx) error) error  // tx.InsertOrder, tx.AppendEvent
func (s *Store) PlaceOrder(o Order) error             // ErrDuplicateOrder, ErrInvalidOrder
func (s *Store) Pending() []Event
func (s *Store) MarkSent(id string) error
func (s *Store) InjectFault(f func(table string) error) // test hook
func NewRelay(s *Store, p Publisher) *Relay
func (r *Relay) RunOnce() (int, error)
func NewIdempotentConsumer(handle func(Event) error) *IdempotentConsumer
func (c *IdempotentConsumer) Consume(e Event) (processed bool, err error)
func (e Event) Encode() string; func DecodeEvent(s string) (Event, error)
```

## Usage

```go
store := outbox.NewStore()
_ = store.PlaceOrder(outbox.Order{ID: "o1", Customer: "ada", TotalCents: 1500})
relay := outbox.NewRelay(store, outbox.PublisherFunc(broker.Publish))
_, _ = relay.RunOnce() // call periodically
```

The integration test `outbox_observer_test.go` relays into the observer
`EventBus` with a lost acknowledgement and shows each order handled once.

## Common mistakes

* Publishing inside the database transaction (a broker call that cannot roll back).
* Marking sent before publishing (events lost on a crash).
* Consumers that are not idempotent.
* Skipping a failed event and publishing later ones (reorders events).

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/outbox/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
