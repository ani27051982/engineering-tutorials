# Publish-Subscribe (broker) (R)

File `microservices/pubsub/pubsub.R` · tests: `tests/unit/test-pubsub.R`, `tests/integration/test-bff-discovery-composition.R`, `tests/regression/test-fixture-pubsub.R`.

## What it is
Publishers send messages to **topics** on a broker (`orders.created`). Each **subscription** has a topic pattern and **its own queue**, so every matching subscription gets its own copy (fan-out). Consumers pull messages when they are ready, acknowledge what they processed, and anything not acknowledged in time is delivered again (at-least-once delivery).

### Compared with the observer lesson
The `behavioral/observer` `EventBus` is in-process and **synchronous**: publishing calls every handler directly, the publisher waits for all of them, a handler's failure reaches the publisher, and nothing is stored: a handler that is not registered at that moment never sees the event. Here the broker **buffers**: `publish` only enqueues and returns an id, each subscriber consumes later at its own pace (in a real system, in another process), and a consumer that crashes before `ack` gets the message again. Publisher and subscribers are decoupled in time, not only in code.

## How it works
- Topics and patterns are dot-separated segments; no segment may be empty, a topic may not contain `*`, and in a pattern a segment containing `*` must be exactly `*`. Invalid names fail with `invalid_topic_error`.
- `*` matches **exactly one** segment: `orders.*` matches `orders.created`, not `orders` nor `orders.created.eu`. Without `*` a pattern matches only the identical topic.
- `publish(topic, payload)` returns `m1`, `m2`, ... and enqueues a copy for every matching subscription; with none the message is dropped. A new subscription only sees messages published after it (no retention).
- `poll(subscription, max)` scans the queue from the oldest message and returns up to `max` messages that are ready or whose visibility timeout has passed (`visible_at <= now`). Each returned message becomes invisible until `now + visibility_timeout_ms`, and its `attempt` grows by one (1 on first delivery). A redelivered message therefore comes before newer ones.
- `ack(subscription, id)` removes a delivered message and returns true; it returns false for unknown, already acknowledged or never delivered ids. Acknowledging in one subscription never touches another subscription's copy.
- `pending_count(subscription)` counts messages still queued (waiting or in flight). An unknown subscription fails with `unknown_subscription_error`; `max < 1` fails with `invalid_argument_error`; a duplicate subscription name fails with `duplicate_subscription_error`.
- Time comes from an injected `clock` function returning milliseconds.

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
| `PubSubBroker$new(visibility_timeout_ms, clock)` | timeout `>= 1` |
| `$subscribe(subscription, pattern)`, `$unsubscribe(subscription)` (logical) | duplicate name: `duplicate_subscription_error` |
| `$publish(topic, payload)` | the message id |
| `$poll(subscription, max_messages)`, `$ack(subscription, message_id)` (logical), `$pending_count(subscription)` | messages are `list(id, topic, payload, attempt)` |
| `topic_matches(pattern, topic)` | the wildcard rule |

## Usage
```r
now <- 0
broker <- PubSubBroker$new(1000, clock = function() now)
broker$subscribe("billing", "orders.*")
broker$subscribe("email", "orders.created")
id <- broker$publish("orders.created", "o-1") # "m1", one copy per subscription
broker$poll("billing", 10)[[1]]$attempt       # 1
now <- 1000                                   # not acknowledged in time
broker$poll("billing", 10)[[1]]$attempt       # 2, redelivered
broker$ack("billing", id)                     # TRUE; email still has its copy
```

## Common mistakes
- Acknowledging before processing: a crash in between loses the message.
- One queue shared by all subscribers: that is competing consumers (each message to one of them), not fan-out.
- Letting `*` match any number of segments, or matching by string prefix.
- A visibility timeout shorter than the processing time, which causes duplicate deliveries.
- Assuming exactly-once delivery and writing a non-idempotent consumer.

## How to run

`pubsub.R` ends with a demo that exercises this lesson and prints each step; it sits in
an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript microservices/pubsub/pubsub.R
```
