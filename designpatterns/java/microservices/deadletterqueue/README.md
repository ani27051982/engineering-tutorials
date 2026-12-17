# Dead Letter Queue

Package `microservices.deadletterqueue` · tests: `tests/unit/microservices/deadletterqueue/`, plus the integration and regression suites. Behaviour matches `fixtures/regression/deadletterqueue.json`; the exact rules are in `designpatterns/contracts/microservices_data.md`.

## How to run

`RetryingConsumer.java` has a `main` that runs this lesson on a small example and prints one line per step: a poison message is retried a bounded number of times (re-queued at the tail so it does not block the others) and then parked in the DLQ with its reason, while good messages are acknowledged. After the bug is fixed, a redrive moves the parked message back and it succeeds.
Run it from the language folder:

```bash
cd designpatterns/java
make run CLASS=microservices.deadletterqueue.RetryingConsumer
# or without make:
mvn -q compile && java -cp target/classes microservices.deadletterqueue.RetryingConsumer
```

## Concept
Some messages can never be processed as they are (malformed data, an unknown product, a bug they trigger). `RetryingConsumer` gives each message at most `maxAttempts` deliveries; when the last one fails, the message moves to a `DeadLetterQueue` with the error and the attempt count instead of being retried forever.

## How it works
- `processNext` takes the head of the `WorkQueue`, counts the attempt and calls the handler. Success → acknowledged. Failure with attempts left → back to the **tail**, so the messages behind a poison message keep flowing. Failure on the last attempt → `DeadLetter(messageId, body, reason, attempts)`.
- `drain` processes until the queue is empty and always terminates.
- After the cause is fixed, `DeadLetterQueue.redrive(queue)` moves every dead letter back to the work queue with a fresh attempt budget.

## When to use it
- Any queue consumer where one bad message must not stop the rest or burn CPU forever.
- You want failed messages kept, with their error, for someone to inspect and replay.

## Trade-offs
| Pro | Con |
|---|---|
| Poison messages stop blocking and looping | Requeueing at the tail gives up strict ordering |
| Failures are kept with their reason, nothing is lost | Someone has to watch the DLQ (alert on its size) |
| Redrive replays them after a fix | Redriving before the fix just dead-letters them again |

A real broker (SQS, RabbitMQ, Kafka with a DLQ topic) also waits between attempts; here everything is synchronous.

## API
| Member | Meaning |
|---|---|
| `WorkQueue()` | `publish(messageId, body)` (the same id twice is allowed), `depth()`, `take()`, `requeue(message)` |
| `QueueMessage` | record `(messageId, body, attempts)` |
| `DeadLetterQueue()` | `entries()`, `size()`, `redrive(WorkQueue)` → count moved |
| `DeadLetter` | record `(messageId, body, reason, attempts)` |
| `RetryingConsumer(queue, deadLetters, Consumer<QueueMessage> handler, maxAttempts)` | `processNext()` → `Optional<Delivery>`, `drain()`, `acked()`; `maxAttempts < 1` throws |
| `Delivery`, `Outcome` | record `(messageId, outcome, attempt)`; `ACKED`, `RETRIED`, `DEAD_LETTERED` |

## Usage
```java
WorkQueue queue = new WorkQueue();
DeadLetterQueue dlq = new DeadLetterQueue();
RetryingConsumer consumer = new RetryingConsumer(queue, dlq, m -> {
    if (m.body().startsWith("poison")) throw new IllegalStateException("cannot process " + m.body());
}, 3);
queue.publish("m1", "poison");
queue.publish("m2", "hello");
consumer.drain();
assertEquals(List.of("m2"), consumer.acked());
assertEquals(1, dlq.size());
```

## Common mistakes
- Retrying at the head of the queue: one poison message blocks everything behind it.
- No attempt limit: a poison message loops forever.
- Dropping the error when dead-lettering, so nobody knows why it failed.
- Redriving without resetting the attempt count, or before deploying the fix.
