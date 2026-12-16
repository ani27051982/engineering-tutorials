# Observer (Go)

**What it is.** Publish/subscribe inside one process. Subscribers register for
a topic on an `EventBus`; `Publish(topic, message)` notifies each of them
synchronously, in subscription order. Publishers do not know who listens.

**When to use it.** Decoupling "something happened" from "who reacts": order
created -> send email, update billing, write audit log.

## Behaviour (matches `fixtures/regression/observer.json`)

* Delivery follows subscription order (a slice per topic, never a map).
* Subscribing the same name to the same topic twice is ignored.
* Unsubscribing an unknown subscriber is a no-op.
* Topics are isolated; publishing to a topic with no subscribers does nothing.

## Trade-offs

* Pro: publishers and subscribers change independently.
* Con: control flow is harder to follow; a slow subscriber slows `Publish`
  (delivery is synchronous). Channels or a worker pool would make it async at
  the cost of ordering guarantees.
* The bus is safe for concurrent use. `Publish` copies the subscriber list and
  calls subscribers *without* holding the lock, so a subscriber may
  unsubscribe itself without deadlocking.

## API

```go
type Subscriber interface { Name() string; Notify(topic, message string) }
func NewSubscriber(name string, fn func(topic, message string)) Subscriber
func NewEventBus() *EventBus
func (b *EventBus) Subscribe(s Subscriber, topic string) bool  // false if duplicate
func (b *EventBus) Unsubscribe(name, topic string) bool
func (b *EventBus) Publish(topic, message string) int          // deliveries
func (b *EventBus) SubscriberCount(topic string) int
```

## Usage

```go
bus := observer.NewEventBus()
bus.Subscribe(observer.NewSubscriber("email", func(_, id string) { sendMail(id) }), "order.created")
bus.Publish("order.created", "o1")
```

## Common mistakes

* Storing subscribers in a map, which makes delivery order random.
* Calling subscribers while holding the lock (deadlock on re-entry).
* Removing from a slice in place while a publisher iterates it.
