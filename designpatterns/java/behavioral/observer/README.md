# Observer

Package `behavioral.observer` · tests: `tests/unit/behavioral/observer/`, plus the integration and regression suites.

## How to run

`EventBus.java` has a `main` that runs this lesson on a small example and prints one line per step: subscribers register for topics, a publish reaches only that topic's subscribers in subscription order, a duplicate subscribe is ignored, and an unsubscribed observer stops hearing events. A null subscriber is rejected.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=behavioral.observer.EventBus
# or without make:
mvn -q compile && java -cp target/classes behavioral.observer.EventBus
```

## Concept
Objects subscribe to topics and are notified when something is published, without the publisher knowing who they are. `EventBus<E>` delivers in subscription order, ignores duplicate subscriptions and lets subscribers unsubscribe safely during delivery. Behaviour matches `observer.json`.

## When to use it
- One event, many independent reactions (send e-mail, update billing, write audit log).
- Decoupling modules that should not import each other.

## Trade-offs
| Pro | Con |
|---|---|
| Publishers and subscribers are decoupled | Control flow is harder to follow |
| Subscribers added/removed at run time | Synchronous delivery: a slow subscriber slows the publisher |
| | A subscriber that throws stops delivery to later ones |
| | Forgotten subscriptions keep objects alive (memory leaks) |

Delivery iterates a `CopyOnWriteArrayList` snapshot, so a subscriber that unsubscribes itself (or subscribes another) during `publish` neither throws `ConcurrentModificationException` nor makes the bus skip the next subscriber (see the named regression test). Duplicate detection uses `equals`; for lambdas that is object identity, so keep the reference you subscribed.

## API
| Member | Meaning |
|---|---|
| `Subscriber<E>.onEvent(topic, event)` | functional interface |
| `boolean subscribe(subscriber, topic)` | false if already subscribed |
| `boolean unsubscribe(subscriber, topic)` | false if it was not subscribed (no-op) |
| `int publish(topic, event)` | number of subscribers called |
| `int subscriberCount(topic)` | |

## Usage
```java
EventBus<String> bus = new EventBus<>();
Subscriber<String> billing = (topic, orderId) -> invoice(orderId);
bus.subscribe(billing, "order.created");
bus.publish("order.created", "o1");
```

## Common mistakes
- Iterating the live list while a subscriber modifies it.
- Subscribing a new lambda instance to unsubscribe (it is a different object, nothing is removed).
- Using the bus for request/response; it is fire-and-forget.
