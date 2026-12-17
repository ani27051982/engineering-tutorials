# Publish-Subscribe (broker) (Go)

Package `pubsub` · tests: `pubsub_test.go` (unit), `tests/integration/bff_discovery_composition_test.go`, `tests/regression/communication_test.go`.

## What it is
Publishers send messages to **topics** on a broker (`orders.created`). Each **subscription** has a topic pattern and **its own queue**, so every matching subscription gets its own copy (fan-out). Consumers pull messages when they are ready, acknowledge what they processed, and anything not acknowledged in time is delivered again (at-least-once delivery).

### Compared with the observer lesson
The `behavioral/observer` bus is in-process and **synchronous**: publishing calls every handler directly, the publisher waits for all of them, a handler's failure reaches the publisher, and nothing is stored: a handler that is not registered at that moment never sees the event. Here the broker **buffers**: `Publish` only enqueues and returns an id, each subscriber consumes later at its own pace (in a real system, in another process), and a consumer that crashes before `Ack` gets the message again. Publisher and subscribers are decoupled in time, not only in code.

## How it works
- Topics and patterns are dot-separated segments; no segment may be empty, a topic may not contain `*`, and in a pattern a segment containing `*` must be exactly `*`. Invalid names fail with `ErrInvalidTopic`.
- `*` matches **exactly one** segment: `orders.*` matches `orders.created`, not `orders` nor `orders.created.eu`. Without `*` a pattern matches only the identical topic.
- `Publish(topic, payload)` returns `m1`, `m2`, ... and enqueues a copy for every matching subscription; with none the message is dropped. A new subscription only sees messages published after it (no retention).
- `Poll(subscription, max)` scans the queue from the oldest message and returns up to `max` messages that are ready or whose visibility timeout has passed (`visibleAt <= now`). Each returned message becomes invisible until `now + visibility timeout`, and its `Attempt` grows by one (1 on first delivery). A redelivered message therefore comes before newer ones.
- `Ack(subscription, id)` removes a delivered message and returns true; it returns false for unknown, already acknowledged or never delivered ids. Acknowledging in one subscription never touches another subscription's copy.
- `PendingCount(subscription)` counts messages still queued (waiting or in flight). An unknown subscription fails with `ErrUnknownSubscription`; `max < 1` fails with `ErrInvalidArgument`; a duplicate subscription name fails with `ErrDuplicateSubscription`.
- Time comes from an injected `now func() time.Time`.

Not included, on purpose: a **dead-letter queue** (a message that always fails is redelivered forever; real brokers move it aside after N attempts, which the attempt counter makes possible) and **retention** for late subscribers (a log-based broker such as Kafka can replay history; this queue-based one cannot).

## When to use it
- Several services must react to the same event and the publisher should not know them.
- Consumers are slower or less available than producers (the queue levels the load).
- The reaction can be eventually consistent. If the caller needs an answer now, use a request (HTTP) instead.

## Trade-offs
| Pro | Con |
|---|---|
| Publisher and subscribers decoupled in time and in deployment | Eventual consistency; harder to trace a request end to end |
| Fan-out: add a subscriber without changing the publisher | At-least-once: duplicates happen, consumers must be idempotent (see `outbox`) |
| A crashed consumer loses nothing; the message comes back | Order holds only within one queue, and a redelivery reorders relative to newer messages |

## API
| Member | Meaning |
|---|---|
| `NewBroker(visibilityTimeout time.Duration, now func() time.Time) (*Broker, error)` | timeout `>= 1ms`; safe for concurrent use |
| `Subscribe(name, pattern) error`, `Unsubscribe(name) bool` | duplicate name: `ErrDuplicateSubscription` |
| `Publish(topic, payload) (string, error)` | the message id |
| `Poll(name, max) ([]Message, error)`, `Ack(name, id) (bool, error)`, `PendingCount(name) (int, error)` | pull, acknowledge, inspect |
| `Message{ID, Topic, Payload, Attempt}` | value type |
| `TopicMatches(pattern, topic) bool` | the wildcard rule |

## Usage
```go
clock := time.UnixMilli(0)
broker, _ := pubsub.NewBroker(time.Second, func() time.Time { return clock })
broker.Subscribe("billing", "orders.*")
broker.Subscribe("email", "orders.created")
id, _ := broker.Publish("orders.created", "o-1") // "m1", one copy per subscription
first, _ := broker.Poll("billing", 10)           // first[0].Attempt == 1
clock = clock.Add(time.Second)                   // not acknowledged in time
again, _ := broker.Poll("billing", 10)           // again[0].Attempt == 2
ok, _ := broker.Ack("billing", id)               // true; email still has its copy
```

## Common mistakes
- Acknowledging before processing: a crash in between loses the message.
- One queue shared by all subscribers: that is competing consumers (each message to one of them), not fan-out.
- Letting `*` match any number of segments, or matching by string prefix.
- A visibility timeout shorter than the processing time, which causes duplicate deliveries.
- Assuming exactly-once delivery and writing a non-idempotent consumer.

## How to run

Run the demo from the Go folder; it walks through this pattern step by step,
including an edge case and an error path, and prints the result of each step.

```bash
cd designpatterns/go
go run ./microservices/pubsub/demo
```

Go cannot put a runnable `main` in a library package, so the demo lives in
`demo/main.go` next to the lesson, as its own `package main` that imports the
lesson package.
