# Publish-Subscribe (broker)

Package `microservices.pubsub` · tests: `tests/unit/microservices/pubsub/`, plus the integration and regression suites (`pubsub.json`).

## How to run

`PubSubBroker.java` has a `main` that runs this lesson on a small example and prints one line per step: each subscription gets its own copy of every matching message (exact topics and `*` wildcards), a polled message that is not acknowledged within the visibility timeout is redelivered with a higher attempt number, and an ack removes it for that subscription only. Invalid topics are rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.pubsub.PubSubBroker
# or without make:
mvn -q compile && java -cp target/classes microservices.pubsub.PubSubBroker
```

## What it is
Publishers send messages to **topics** on a broker (`orders.created`). Each **subscription** has a topic pattern and **its own queue**, so every matching subscription gets its own copy (fan-out). Consumers pull messages when they are ready, acknowledge what they processed, and anything not acknowledged in time is delivered again (at-least-once delivery).

### Compared with the observer lesson
The `behavioral/observer` `EventBus` is in-process and **synchronous**: `publish` calls every handler directly on the publisher's thread, the publisher waits for all of them, a handler's exception reaches the publisher, and nothing is stored: a handler that is not registered at that moment never sees the event. Here the broker **buffers**: `publish` only enqueues and returns an id, each subscriber consumes later at its own pace (in a real system, in another process), and a consumer that crashes before `ack` gets the message again. Publisher and subscribers are decoupled in time, not only in code.

## How it works
- Topics and patterns are dot-separated segments; no segment may be empty, a topic may not contain `*`, and in a pattern a segment containing `*` must be exactly `*`. Invalid names throw `InvalidTopicException`.
- `*` matches **exactly one** segment: `orders.*` matches `orders.created`, not `orders` nor `orders.created.eu`. Without `*` a pattern matches only the identical topic.
- `publish(topic, payload)` returns `m1`, `m2`, ... and enqueues a copy for every matching subscription; with none the message is dropped. A new subscription only sees messages published after it (no retention).
- `poll(subscription, max)` scans the queue from the oldest message and returns up to `max` messages that are ready or whose visibility timeout has passed (`visibleAt <= now`). Each returned message becomes invisible until `now + visibilityTimeout`, and its `attempt` grows by one (1 on first delivery). A redelivered message therefore comes before newer ones.
- `ack(subscription, id)` removes a delivered message and returns `true`; it returns `false` for unknown, already acknowledged or never delivered ids. Acknowledging in one subscription never touches another subscription's copy.
- `pendingCount(subscription)` counts messages still queued (waiting or in flight). Unknown subscriptions throw `UnknownSubscriptionException`; `max < 1` throws `IllegalArgumentException`.
- Time is an injected `LongSupplier` clock in milliseconds.

Not included, on purpose: a **dead-letter queue** (a message that always fails is redelivered forever; real brokers move it aside after N attempts, which `attempt` makes possible) and **retention** for late subscribers (a log-based broker such as Kafka can replay history; this queue-based one cannot).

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
| `PubSubBroker(visibilityTimeoutMillis, clock)` | timeout `>= 1` |
| `subscribe(subscription, pattern)`, `boolean unsubscribe(subscription)` | duplicate name throws `DuplicateSubscriptionException` |
| `String publish(topic, payload)` | message id |
| `List<Message> poll(subscription, maxMessages)`, `boolean ack(subscription, messageId)`, `int pendingCount(subscription)` | pull, acknowledge, inspect |
| `Message(id, topic, payload, attempt)` | immutable record |
| `static boolean topicMatches(pattern, topic)` | the wildcard rule |

## Usage
```java
AtomicLong now = new AtomicLong();
PubSubBroker broker = new PubSubBroker(1_000, now::get);
broker.subscribe("billing", "orders.*");
broker.subscribe("email", "orders.created");
broker.publish("orders.created", "o-1");          // m1, one copy per subscription
Message m = broker.poll("billing", 10).get(0);    // attempt 1
now.set(1_000);                                   // not acked in time
broker.poll("billing", 10).get(0).attempt();      // 2, redelivered
broker.ack("billing", m.id());                    // true; email still has its copy
```

## Common mistakes
- Acknowledging before processing: a crash in between loses the message.
- One queue shared by all subscribers: that is competing consumers (each message to one of them), not fan-out.
- Letting `*` match any number of segments, or matching by string prefix.
- A visibility timeout shorter than the processing time, which causes duplicate deliveries.
- Assuming exactly-once delivery and writing a non-idempotent consumer.
