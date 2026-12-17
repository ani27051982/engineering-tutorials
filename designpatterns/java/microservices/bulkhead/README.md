# Bulkhead (Java)

**What it is.** Give every downstream dependency its own small pool of
concurrent-call slots (and its own short waiting queue), the way a ship's
bulkheads split the hull so one leak cannot sink the whole ship. An order
service that calls `payments` and `catalog` gets one bulkhead per
dependency, so a slow `payments` service that holds all of *its* slots
cannot take any of `catalog`'s.

Code: Bulkhead.java, BulkheadRegistry.java, Admission.java, BulkheadFullException.java.

## How to run

`Bulkhead.java` has a `main` that runs this lesson on a small example and prints one line per step: each downstream gets its own small pool of slots and a FIFO queue, so a slow payments service can fill its own bulkhead (active, queued, rejected) while calls to the catalog still run. Shows release handing the slot to the oldest waiter, the synchronous wrapper failing fast when full, and releasing an unknown call.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.bulkhead.Bulkhead
# or without make:
mvn -q compile && java -cp target/classes microservices.bulkhead.Bulkhead
```

## How it works

```text
acquire(id)  slot free                        -> active    (runs now)
             all slots busy, queue has room   -> queued    (FIFO, waits)
             all slots busy, queue full       -> rejected  (fail fast, counted)
release(id)  queue not empty -> the OLDEST queued call takes the freed slot
```

* Invariant: the queue is only non-empty while every slot is taken, so a new
  call can never overtake one that is already waiting.
* `acquire`/`release` model calls that span time (start now, finish later);
  that is how the queue becomes visible in a deterministic, single-threaded
  lesson.
* The call wrapper (`execute`) runs one call in a free slot and **always**
  releases the slot afterwards, also when the call fails. A synchronous
  caller cannot wait in the queue, so the wrapper rejects at once when no
  slot is free (and counts the rejection).
* A registry keeps one bulkhead per downstream name. Counters (`active`,
  `queued`, `rejected`, `saturated`) feed dashboards and health checks.

Behaviour matches `fixtures/regression/bulkhead.json`.

## When to use it

* A service calls several dependencies and one of them can become slow
  (timeouts, GC pauses, a struggling database).
* You want a slow dependency to cost you *only* its own feature, not every
  request thread or connection in the process.
* Pair it with a timeout (slots are freed in bounded time) and a fallback
  (a rejected call still gets an answer).

## Trade-offs

* **Pro:** failure isolation; predictable resource use per dependency; a
  clear saturation signal for health checks and autoscaling.
* **Con:** you must size each pool. Too small rejects healthy traffic; too
  large isolates nothing. Idle slots of one pool cannot help another.
* **Queue vs reject:** a short queue absorbs bursts; a long queue only adds
  latency in front of a dependency that is already too slow. `max_queue = 0`
  means "fail fast".

## Public API

| Member | Meaning |
|---|---|
| `new Bulkhead(name, maxConcurrent, maxQueue)` | `IllegalArgumentException` if `maxConcurrent < 1` or `maxQueue < 0` |
| `Admission acquire(callId)` | `ACTIVE`, `QUEUED` or `REJECTED` (`value()` gives `"active"`...); `IllegalArgumentException` for an id already admitted |
| `Optional<String> release(callId)` | the promoted call id; `IllegalArgumentException` if the id is not active |
| `<T> T execute(Supplier<T>)` | runs in a slot, always releases; `BulkheadFullException` (`httpStatus() == 503`) when full |
| `activeCount()`, `queuedCount()`, `rejectedCount()`, `isSaturated()` | counters |
| `new BulkheadRegistry()`, `register(name, maxConcurrent, maxQueue)`, `get(name)`, `names()` | one bulkhead per dependency; duplicate or unknown names throw |

## Usage

```java
BulkheadRegistry registry = new BulkheadRegistry();
Bulkhead payments = registry.register("payments", 1, 1);
payments.acquire("p1");                  // ACTIVE
payments.acquire("p2");                  // QUEUED
payments.acquire("p3");                  // REJECTED
payments.release("p1");                  // Optional[p2]: the oldest waiter takes the slot

Bulkhead catalog = registry.register("catalog", 2, 0);
String page = catalog.execute(() -> catalogClient.page("sku-1")); // payments cannot block this
```

## Common mistakes

* One shared pool for every dependency: that is exactly the coupling the
  pattern removes.
* Releasing the slot only on success: every failure leaks a slot until the
  bulkhead rejects everything.
* Promoting the newest queued call (LIFO) instead of the oldest: the first
  caller can starve.
* Letting the synchronous wrapper grab a free slot while others wait in the
  queue (it would overtake them).
* No timeout on the protected call: a hung call holds its slot forever.
