# Observer (Node.js)

**What it is.** Subscribers register interest in a topic; publishers send to
the topic without knowing who listens. Here: an in-process `EventBus`.

**When to use it.** One event must trigger several independent reactions
(billing, e-mail, analytics) and the publisher should not depend on them.

## Rules (match `fixtures/regression/observer.json`)

- Delivery follows subscription order.
- Subscribing the same subscriber to the same topic twice is ignored.
- Unsubscribing someone who is not subscribed is a no-op.
- Topics are isolated; publishing to an empty topic is fine.

Two extra safety rules: `publish` iterates over a *copy* of the list, so a
subscriber that unsubscribes during delivery cannot make the bus skip the
next one; and a throwing subscriber does not stop the others (errors are
re-thrown together as an `AggregateError`).

## Trade-offs

- **Pro:** loose coupling; add reactions without touching the publisher.
- **Con:** control flow is harder to follow; a slow subscriber slows
  `publish` (it is synchronous).
- **Con:** forgotten subscriptions keep objects alive (memory leaks).

**Node.js notes.** `node:events` `EventEmitter` is the everyday tool, but it
registers the same listener twice; writing the bus shows the pattern and lets
us pick the semantics.

## API

| Member | Description |
|---|---|
| `subscribe(subscriber, topic)` | `true` if added, `false` if duplicate |
| `unsubscribe(subscriber, topic)` | `true` if removed |
| `publish(topic, message)` | number delivered; `AggregateError` if any failed |
| `subscriberCount(topic)` | |
| `new RecordingSubscriber(name, log)` | pushes `"name:message"` into `log` |

A subscriber is any object with `name` and `update(topic, message)`.

## Usage

```js
const bus = new EventBus();
const log = [];
bus.subscribe(new RecordingSubscriber('billing', log), 'order.created');
bus.publish('order.created', 'o1'); // log: ['billing:o1']
```

## Common mistakes

- Mutating the subscriber list while iterating it.
- Letting one failing subscriber prevent delivery to the rest.
- Never unsubscribing.

## How to run

`event-bus.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node behavioral/observer/event-bus.js
```
