# Dead Letter Queue

**Give each message a limited number of delivery attempts. A message that
keeps failing moves, with its error and attempt count, to a dead letter queue
so the rest of the queue keeps flowing; after a fix it is redriven.**

```text
work queue: [m1 ok] [m2 poison] [m3 ok]          max_attempts = 3
deliveries: m1 acked@1, m2 retried@1, m3 acked@1, m2 retried@2, m2 dead_lettered@3
DLQ:        m2 "cannot process poison", 3 attempts  --redrive after the fix--> work queue
```

Behaviour matches `fixtures/regression/deadletterqueue.json`; the exact rules are in
`designpatterns/contracts/microservices_data.md`.

## The problem it solves

A poison message (malformed, refers to missing data, triggers a bug) fails
every time. Retried forever it wastes capacity; retried at the head of the
queue it blocks every message behind it.

## How it works

- `RetryingConsumer(queue, dead_letters, handler, max_attempts)`;
  `max_attempts` must be at least 1.
- `process_next()` takes the head of the `WorkQueue`, increments its
  `attempts` and calls the handler, which sees the current attempt number:
  - success: acknowledged, `Delivery(id, ACKED, attempt)`;
  - failure with attempts left: back to the **tail** of the queue
    (`RETRIED`), so later messages are processed meanwhile;
  - failure on the last attempt: `DeadLetter(id, body, reason, attempts)` in
    the `DeadLetterQueue` (`DEAD_LETTERED`); `reason` is the error message.
- `drain()` processes until the queue is empty. It always ends, because each
  message is acked or dead-lettered within `max_attempts` deliveries.
- `DeadLetterQueue.redrive(queue)` moves every dead letter back to the tail of
  the work queue with a fresh attempt budget and returns the count. Redriving
  before the fix only sends the messages to the DLQ again.

## When to use

- Any asynchronous consumer where one bad message must not stop the others:
  order events, webhooks, import jobs.
- Together with an idempotent consumer (`../idempotentconsumer`): retries and
  redrives deliver a message more than once.

## Trade-offs

- Pro: the queue keeps moving, failures are visible in one place with their
  reason, nothing is silently dropped.
- Con: retrying at the tail gives up strict order between a failed message and
  the ones after it. If order matters per key (per order id), hold back only
  that key.
- Con: someone has to watch the DLQ; an unmonitored DLQ is a slower way to
  lose messages.
- Real brokers also wait between attempts (backoff, see `../retry`); here
  retries are immediate so the tests stay deterministic.

## API

| Member | Meaning |
|---|---|
| `WorkQueue()` | `publish(message_id, body)`, `depth() -> int`, `take()`, `requeue(message)` |
| `QueueMessage(message_id, body, attempts=0)` | `attempts` = deliveries so far |
| `RetryingConsumer(queue, dead_letters, handler, max_attempts)` | `process_next() -> Delivery \| None`, `drain() -> list[Delivery]`, `acked() -> list[str]`; `ValueError` if `max_attempts < 1` |
| `Delivery(message_id, outcome, attempt)`, `Outcome` | `ACKED`, `RETRIED`, `DEAD_LETTERED` (values `"acked"`, ...) |
| `DeadLetterQueue()` | `entries() -> list[DeadLetter]`, `size()`, `redrive(into) -> int`, `add(letter)` |
| `DeadLetter(message_id, body, reason, attempts)` | Frozen dataclass |

## Usage

```python
from microservices.deadletterqueue import DeadLetter, DeadLetterQueue, QueueMessage, RetryingConsumer, WorkQueue

def handler(message: QueueMessage) -> None:
    if message.body == "poison":
        raise ValueError("cannot parse")

queue, dlq = WorkQueue(), DeadLetterQueue()
consumer = RetryingConsumer(queue, dlq, handler, max_attempts=2)
for message_id, body in [("m1", "ok"), ("m2", "poison"), ("m3", "ok")]:
    queue.publish(message_id, body)
consumer.drain()
assert consumer.acked() == ["m1", "m3"]
assert dlq.entries() == [DeadLetter("m2", "poison", "cannot parse", 2)]
```

## Common mistakes

- Retrying in place at the head of the queue: one poison message blocks
  everything.
- No attempt limit, or dropping the message after the last attempt instead of
  parking it.
- Losing the reason and the attempt count, so nobody can tell why a message
  died.
- Redriving without resetting the attempt count, or before the cause is fixed.

## How to run

The `main()` at the end of [dead_letter_queue.py](dead_letter_queue.py) is a
runnable demo (a poison message is retried, then parked in the dead letter
queue, then redriven after a fix); run it from the language folder:

```bash
cd designpatterns/python
python3 -m microservices.deadletterqueue.dead_letter_queue
```
