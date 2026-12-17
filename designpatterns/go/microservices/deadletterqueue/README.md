# Dead Letter Queue (Go)

**What it is.** A consumer with a maximum number of delivery attempts. A
message that keeps failing (a *poison message*) is retried and then moved to
a `DeadLetterQueue` with the error and the attempt count, instead of being
retried forever. `Redrive` moves dead letters back after a fix.

Behaviour matches `fixtures/regression/deadletterqueue.json`; the exact rules
are in `designpatterns/contracts/microservices_data.md`.

## How it works

1. `ProcessNext` takes the head of the `WorkQueue`, counts the attempt and
   calls the handler. Success → `Acked`. Failure with attempts left →
   `Retried`, back to the **tail**, so the messages behind a poison message
   keep flowing. Failure on the last attempt → `DeadLettered`, with
   `DeadLetter{MessageID, Body, Reason, Attempts}` (`Reason` is `err.Error()`).
2. `Drain` processes until the queue is empty and always terminates.
3. `Redrive(queue)` moves every dead letter back with a fresh attempt budget.

**When to use it.** Any queue consumer where one bad message must not stop
the rest, and failed messages must be kept for someone to inspect and replay.

## Trade-offs

* Pro: poison messages stop blocking and looping; nothing is lost.
* Con: requeueing at the tail gives up strict ordering; someone must watch
  the DLQ (alert on its size).
* A real broker also waits between attempts; here everything is synchronous.

## API

```go
func NewWorkQueue() *WorkQueue // Publish(id, body), Depth(), Take(), Requeue(m)
func NewDeadLetterQueue() *DeadLetterQueue // Entries(), Size(), Add(l), Redrive(into *WorkQueue) int
func NewRetryingConsumer(q *WorkQueue, d *DeadLetterQueue, handler func(QueueMessage) error, maxAttempts int) (*RetryingConsumer, error) // ErrInvalidMaxAttempts
func (c *RetryingConsumer) ProcessNext() (Delivery, bool) // Delivery{MessageID, Outcome, Attempt}
func (c *RetryingConsumer) Drain() []Delivery
func (c *RetryingConsumer) Acked() []string
// Outcome: Acked ("acked"), Retried ("retried"), DeadLettered ("dead_lettered")
```

## Usage

```go
q, d := deadletterqueue.NewWorkQueue(), deadletterqueue.NewDeadLetterQueue()
c, _ := deadletterqueue.NewRetryingConsumer(q, d, func(m deadletterqueue.QueueMessage) error {
	if m.Body == "poison" {
		return errors.New("cannot process poison")
	}
	return nil
}, 3)
q.Publish("m1", "poison")
q.Publish("m2", "hello")
c.Drain()   // m1 retried twice then dead-lettered; m2 acked
d.Entries() // [{m1 poison cannot process poison 3}]
```

## Common mistakes

* Retrying at the head of the queue: one poison message blocks everything.
* No attempt limit, so a poison message loops forever.
* Dropping the error when dead-lettering.
* Redriving without resetting attempts, or before the fix is deployed.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/deadletterqueue/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
