# Dead Letter Queue (Node.js)

**What it is.** A consumer with a maximum number of delivery attempts. A
message that keeps failing (a *poison message*) is retried and then moved to a
`DeadLetterQueue` with the error and the attempt count, instead of being
retried forever. `redrive` moves dead letters back after a fix.

Behaviour matches `fixtures/regression/deadletterqueue.json`; the exact rules
are in `designpatterns/contracts/microservices_data.md`.

**How it works.** `processNext()` takes the head of the `WorkQueue`, counts the
attempt and calls the handler. Success → acknowledged. Failure with attempts
left → back to the **tail**, so the messages behind a poison message keep
flowing. Failure on the last attempt → a dead letter
`{ messageId, body, reason, attempts }`. `drain()` processes until the queue
is empty and always terminates. `dlq.redrive(queue)` moves every dead letter
back with a fresh attempt budget.

**When to use it.** Any queue consumer where one bad message must not stop the
rest, and failed messages must be kept for someone to inspect and replay.

## Trade-offs

- **Pro:** poison messages stop blocking and looping; nothing is lost.
- **Con:** requeueing at the tail gives up strict ordering.
- **Con:** someone must watch the DLQ (alert on its size).
- A real broker also waits between attempts; here everything is synchronous.

## API

| Member | Description |
|---|---|
| `new WorkQueue()` | `publish(messageId, body)` (the same id twice is allowed), `depth()`, `take()`, `requeue(message)` |
| `new DeadLetterQueue()` | `entries()`, `size()`, `redrive(queue)` → count, `add(letter)` |
| `new RetryingConsumer(queue, dlq, handler, maxAttempts)` | `handler({ messageId, body, attempts })` is synchronous (a promise is not awaited) and throws to fail; `processNext()` → delivery or `null`, `drain()`, `acked()`; `RangeError` if `maxAttempts < 1` |
| `Outcome` | `ACKED` (`'acked'`), `RETRIED` (`'retried'`), `DEAD_LETTERED` (`'dead_lettered'`) |

## Usage

```js
const queue = new WorkQueue();
const dlq = new DeadLetterQueue();
const consumer = new RetryingConsumer(queue, dlq, (m) => {
  if (m.body.startsWith('poison')) throw new Error(`cannot process ${m.body}`);
}, 3);
queue.publish('m1', 'poison');
queue.publish('m2', 'hello');
consumer.drain();
consumer.acked(); // ['m2']
dlq.entries(); // [{ messageId: 'm1', body: 'poison', reason: 'cannot process poison', attempts: 3 }]
```

## Common mistakes

- Retrying at the head of the queue: one poison message blocks everything.
- No attempt limit, so a poison message loops forever.
- Dropping the error when dead-lettering.
- Redriving without resetting attempts, or before the fix is deployed.

## How to run

`dead-letter-queue.js` ends with a `main()` that demonstrates the pattern step by step;
run the file directly from the language folder (importing it does not run the
demo):

```bash
cd designpatterns/nodejs
node microservices/deadletterqueue/dead-letter-queue.js
```
