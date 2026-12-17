# Idempotent Consumer (Go)

**What it is.** Brokers deliver *at least once*, so a message can arrive
twice. `IdempotentMessageConsumer` remembers the ids it has processed and
skips a known id, so a billing handler charges each message once. (The
`outbox` package has a minimal de-duplicating consumer; this one adds the
transaction and the retention window.)

Behaviour matches `fixtures/regression/idempotentconsumer.json`; the exact
rules are in `designpatterns/contracts/microservices_data.md`.

## How it works

1. The handler writes through a `*ConsumerTransaction`. On success the writes
   and the message id commit together; if the handler returns an error the
   writes are dropped, the id is **not** recorded and the error is returned,
   so a redelivery tries again.
2. `RecordFirstConsumer` shows the bug this prevents: it records the id
   first, the handler fails, and the redelivery is skipped. The effect is lost.
3. Memory stays bounded: an id is forgotten `retentionMs` after it was
   processed, on an injected clock (exactly `retentionMs` old is forgotten).
   The window must be longer than the broker's longest redelivery delay.

**When to use it.** Any consumer of an at-least-once broker whose effect is
not naturally idempotent (charging, emailing, incrementing).

## Trade-offs

* Pro: effectively-once processing; retries become safe.
* Con: processed ids need storage in the same database as the effect.
* Con: the retention window trades memory for a documented risk of late duplicates.

## API

```go
type Handler func(m Message, tx *ConsumerTransaction) error // tx.Get(key) int, tx.Put(key, value)
func New(handler Handler, clock func() int64, retentionMs int64) (*IdempotentMessageConsumer, error) // ErrInvalidRetention
func (c *IdempotentMessageConsumer) Handle(m Message) (processed bool, err error)
func (c *IdempotentMessageConsumer) Value(key string) int
func (c *IdempotentMessageConsumer) Remembered() int
func (c *IdempotentMessageConsumer) Duplicates() int
func NewRecordFirstConsumer(handler Handler) *RecordFirstConsumer // the bug, for comparison
```

## Usage

```go
var now int64
billing, _ := idempotentconsumer.New(func(m idempotentconsumer.Message, tx *idempotentconsumer.ConsumerTransaction) error {
	tx.Put("acct-1", tx.Get("acct-1")+500)
	return nil
}, func() int64 { return now }, 60000)
billing.Handle(idempotentconsumer.Message{MessageID: "m1"}) // true
billing.Handle(idempotentconsumer.Message{MessageID: "m1"}) // false: duplicate
```

## Common mistakes

* Recording the id before the effect, or after it in a separate step.
* Keeping ids forever, or a retention window shorter than the redelivery delay.
* De-duplicating on the body instead of a sender-chosen id.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/idempotentconsumer/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
