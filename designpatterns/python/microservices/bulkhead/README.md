# Bulkhead (Python)

**What it is.** Give every downstream dependency its own small pool of
concurrent-call slots (and its own short waiting queue), the way a ship's
bulkheads split the hull so one leak cannot sink the whole ship. An order
service that calls `payments` and `catalog` gets one bulkhead per
dependency, so a slow `payments` service that holds all of *its* slots
cannot take any of `catalog`'s.

Code: bulkhead.py.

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
| `Bulkhead(name, max_concurrent, max_queue)` | `ValueError` if `max_concurrent < 1` or `max_queue < 0` |
| `acquire(call_id) -> Admission` | `Admission.ACTIVE / QUEUED / REJECTED` (a `StrEnum`: `"active"`...); `ValueError` for an id already admitted |
| `release(call_id) -> str \| None` | the promoted call id; `ValueError` if the id is not active |
| `execute(operation)` | runs in a slot, always releases; `BulkheadFullError` (`http_status = 503`) when full |
| `active_count`, `queued_count`, `rejected_count`, `is_saturated` | properties |
| `BulkheadRegistry()`: `register(...)`, `get(name)`, `names()` | `ValueError` on a duplicate, `KeyError` on an unknown name |

## Usage

```python
from microservices.bulkhead import BulkheadRegistry

registry = BulkheadRegistry()
payments = registry.register("payments", max_concurrent=1, max_queue=1)
payments.acquire("p1")        # Admission.ACTIVE
payments.acquire("p2")        # Admission.QUEUED
payments.acquire("p3")        # Admission.REJECTED
assert payments.release("p1") == "p2"   # the oldest waiter takes the slot

catalog = registry.register("catalog", max_concurrent=2, max_queue=0)
page = catalog.execute(lambda: "page:sku-1")   # payments cannot block this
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

## How to run

The `main()` at the end of [bulkhead.py](bulkhead.py) is a runnable demo
(per-dependency pools: admit, queue, reject, hand a slot to the oldest waiter);
run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.bulkhead.bulkhead
```
