# Observer (publish/subscribe)

**Objects subscribe to topics and are notified when something is published there.**
`EventBus` decouples publishers from subscribers: neither knows the other,
both only know the bus and a topic name.

Behaviour matches `fixtures/regression/observer.json`.

## Rules

- Delivery follows subscription order within a topic.
- Subscribing the same subscriber twice to the same topic is ignored.
- Unsubscribing something that is not subscribed is a no-op.
- `publish` iterates over a snapshot, so a handler may unsubscribe itself (or
  others) without making the bus skip the next subscriber.
- A handler that raises stops that publish and the error reaches the publisher
  (fail fast; real buses often isolate handlers and log instead).

## When to use

- Several independent reactions to one event (billing, e-mail, analytics on
  `order.created`).
- You want to add reactions without editing the code that raises the event.

## Trade-offs

- Pro: loose coupling, easy to add subscribers.
- Con: control flow becomes implicit ("who reacts to this?").
- Con: synchronous, in-process delivery; a slow subscriber slows the publisher.
- Con: subscribers that are never unsubscribed keep objects alive (memory leak).

## API

| Member | Meaning |
|---|---|
| `Subscriber` | Protocol: `name`, `on_event(topic, message)` |
| `EventBus.subscribe(sub, topic)` / `unsubscribe(sub, topic)` | Return `True` if something changed |
| `EventBus.publish(topic, message)` | Returns the number of deliveries |
| `EventBus.subscribers(topic)` | Names in delivery order |
| `RecordingSubscriber(name, log)` | Appends `"name:message"`; equal by name |
| `CallbackSubscriber(name, fn)` | Wraps a function `fn(topic, message)` |

## Usage

```python
from behavioral.observer import EventBus, RecordingSubscriber

bus, log = EventBus(), []
bus.subscribe(RecordingSubscriber("billing", log), "order.created")
bus.subscribe(RecordingSubscriber("email", log), "order.created")
bus.publish("order.created", "o1")
assert log == ["billing:o1", "email:o1"]
```

## Common mistakes

- Iterating the live subscriber list while a handler unsubscribes (skips the
  next subscriber; there is a named regression test for this).
- Storing subscribers in a `set`: delivery order becomes arbitrary.
- Allowing duplicate subscriptions, so one subscriber gets every event twice.

## How to run

The `main()` at the end of [event_bus.py](event_bus.py) is a runnable demo
(subscribers on topics, duplicate subscribe, unsubscribe during delivery, a
failing subscriber); run it from the language folder:

```bash
cd designpatterns/python
python3 -m behavioral.observer.event_bus
```
