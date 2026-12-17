# Publish-Subscribe (broker)

Package `microservices.pubsub` (`pubsub.py`) · tests: `tests/unit/test_pubsub.py`, `tests/integration/test_bff_discovery_composition.py`, `tests/regression/test_fixture_pubsub.py`.

## What it is
Publishers send messages to **topics** on a broker (`orders.created`). Each **subscription** has a topic pattern and **its own queue**, so every matching subscription gets its own copy (fan-out). Consumers pull messages when they are ready, acknowledge what they processed, and anything not acknowledged in time is delivered again (at-least-once delivery).

### Compared with the observer lesson
The `behavioral/observer` `EventBus` is in-process and **synchronous**: publishing calls every handler directly, the publisher waits for all of them, a handler's failure reaches the publisher, and nothing is stored: a handler that is not registered at that moment never sees the event. Here the broker **buffers**: `publish` only enqueues and returns an id, each subscriber consumes later at its own pace (in a real system, in another process), and a consumer that crashes before `ack` gets the message again. Publisher and subscribers are decoupled in time, not only in code.

## How it works
- Topics and patterns are dot-separated segments; no segment may be empty, a topic may not contain `*`, and in a pattern a segment containing `*` must be exactly `*`. Invalid names fail with `InvalidTopicError`.
- `*` matches **exactly one** segment: `orders.*` matches `orders.created`, not `orders` nor `orders.created.eu`. Without `*` a pattern matches only the identical topic.
- `publish(topic, payload)` returns `m1`, `m2`, ... and enqueues a copy for every matching subscription; with none the message is dropped. A new subscription only sees messages published after it (no retention).
- `poll(subscription, max)` scans the queue from the oldest message and returns up to `max` messages that are ready or whose visibility timeout has passed (`visible_at <= now`). Each returned message becomes invisible until `now + visibility_timeout_ms`, and its `attempt` grows by one (1 on first delivery). A redelivered message therefore comes before newer ones.
- `ack(subscription, id)` removes a delivered message and returns true; it returns false for unknown, already acknowledged or never delivered ids. Acknowledging in one subscription never touches another subscription's copy.
- `pending_count(subscription)` counts messages still queued (waiting or in flight). An unknown subscription fails with `UnknownSubscriptionError`; `max < 1` fails with `ValueError`; a duplicate subscription name fails with `DuplicateSubscriptionError`.
- Time comes from an injected `clock` callable returning milliseconds.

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
| `PubSubBroker(visibility_timeout_ms, clock)` | timeout `>= 1`; thread-safe |
| `subscribe(subscription, pattern)`, `unsubscribe(subscription) -> bool` | duplicate name: `DuplicateSubscriptionError` |
| `publish(topic, payload) -> str` | the message id |
| `poll(subscription, max_messages) -> list[Message]`, `ack(subscription, message_id) -> bool`, `pending_count(subscription)` | pull, acknowledge, inspect |
| `Message(id, topic, payload, attempt)` | frozen dataclass |
| `topic_matches(pattern, topic)` | the wildcard rule |

## Usage
```python
from microservices.pubsub import PubSubBroker

now = [0]
broker = PubSubBroker(visibility_timeout_ms=1_000, clock=lambda: now[0])
broker.subscribe("billing", "orders.*")
broker.subscribe("email", "orders.created")
message_id = broker.publish("orders.created", "o-1")  # "m1", one copy per subscription
assert broker.poll("billing", 10)[0].attempt == 1
now[0] = 1_000                                         # not acknowledged in time
assert broker.poll("billing", 10)[0].attempt == 2      # redelivered
assert broker.ack("billing", message_id)               # email still has its copy
```

## Common mistakes
- Acknowledging before processing: a crash in between loses the message.
- One queue shared by all subscribers: that is competing consumers (each message to one of them), not fan-out.
- Letting `*` match any number of segments, or matching by string prefix.
- A visibility timeout shorter than the processing time, which causes duplicate deliveries.
- Assuming exactly-once delivery and writing a non-idempotent consumer.

## How to run

The `main()` at the end of [pubsub.py](pubsub.py) is a runnable demo (fan-out
to subscriptions, wildcard topics, ack, and redelivery after the visibility
timeout); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.pubsub.pubsub
```
