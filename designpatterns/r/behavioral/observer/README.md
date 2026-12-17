# Observer (R)

**What it is.** Subjects notify interested observers without knowing who they are. Here it
is the publish/subscribe flavour: an in-process `EventBus` with
`subscribe(subscriber, topic, handler)`, `unsubscribe(subscriber, topic)` and
`publish(topic, message)`.

**When to use it.** One event must trigger several independent reactions (billing, email,
analytics) and you do not want the publisher to call each of them by name.

## Trade-offs

| Pros | Cons |
|---|---|
| Publishers and subscribers are decoupled | Control flow is harder to follow |
| Add reactions without touching the publisher | A slow or failing handler affects the publisher (synchronous delivery) |
| Deterministic, in-order delivery in-process | No persistence: use an outbox/broker across processes |

## Guarantees (match `fixtures/regression/observer.json`)

* Delivery order = subscription order.
* A subscriber id appears at most once per topic (a duplicate subscribe is ignored).
* Unsubscribing an unknown subscriber is a no-op.
* `publish()` iterates over a snapshot, so a handler that unsubscribes during delivery
  cannot make the loop skip the next subscriber.
* A handler error propagates to the publisher (used by the outbox relay to retry).

## API

| Method | Returns |
|---|---|
| `EventBus$new()` | bus |
| `$subscribe(subscriber, topic, handler = no-op)` | `TRUE` if added, `FALSE` if duplicate (invisible) |
| `$unsubscribe(subscriber, topic)` | `TRUE` if removed (invisible) |
| `$publish(topic, message)` | ids that received it (invisible) |
| `$subscribers(topic)` | ids in delivery order |

Handlers are called as `handler(message, topic)`.

## Usage

```r
bus <- EventBus$new()
bus$subscribe("billing", "order.created", function(msg, topic) cat("bill", msg, "\n"))
bus$publish("order.created", "o1")
```

## Common mistakes

* Building handlers in a loop without `force()`-ing the captured name (they all see the
  last value).
* Iterating the live subscriber list while handlers modify it.
* Expecting delivery to survive a crash: this bus is in-memory only.

## How to run

`observer.R` ends with a demo that exercises this lesson and prints each step; it sits
in an `if (sys.nframe() == 0L)` block, so it runs only when the file is executed as a
script, never when `load_all.R` or the tests source it:

```bash
cd designpatterns/r
Rscript behavioral/observer/observer.R
```
