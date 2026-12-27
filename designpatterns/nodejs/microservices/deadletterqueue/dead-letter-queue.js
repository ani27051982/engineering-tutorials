/**
 * Dead Letter Queue: park messages that keep failing instead of retrying forever.
 *
 * Some messages can never be processed as they are: malformed data, a product
 * that does not exist, a bug the message happens to trigger. Retrying such a
 * *poison message* forever wastes work and, if the queue is processed in
 * order, blocks every message behind it.
 *
 * {@link RetryingConsumer} gives each message at most `maxAttempts`
 * deliveries. A failed message goes back to the *tail* of the work queue, so
 * the messages behind it are processed meanwhile. When the last attempt
 * fails, the message moves to the {@link DeadLetterQueue} with the error and
 * the attempt count. After the bug is fixed, `redrive` puts the messages back
 * with a fresh attempt budget.
 *
 * Everything is in memory and synchronous; a real broker (SQS, RabbitMQ,
 * Kafka with a DLQ topic) also waits between attempts.
 *
 * @module microservices/deadletterqueue/dead-letter-queue
 *
 * @author Animesh Kumar Dubey
 */

/**
 * A message in the work queue; `attempts` counts deliveries so far.
 * @typedef {{messageId: string, body: string, attempts: number}} QueueMessage
 */

/**
 * A message that used up its attempts, with the last error message.
 * @typedef {{messageId: string, body: string, reason: string, attempts: number}} DeadLetter
 */

/** What happened to one delivery. */
export const Outcome = Object.freeze({
  /** The handler succeeded; the message is gone. */
  ACKED: 'acked',
  /** The handler failed; the message went back to the tail of the queue. */
  RETRIED: 'retried',
  /** The handler failed on the last attempt; the message is in the DLQ. */
  DEAD_LETTERED: 'dead_lettered',
});

/**
 * The result of {@link RetryingConsumer#processNext}.
 * @typedef {{messageId: string, outcome: string, attempt: number}} Delivery
 */

/** A FIFO of messages waiting to be processed. */
export class WorkQueue {
  /** @type {QueueMessage[]} */
  #messages = [];

  /**
   * Adds a message at the tail. The same id may be published twice (at-least-once).
   * @param {string} messageId @param {string} body
   */
  publish(messageId, body) {
    this.#messages.push({ messageId, body, attempts: 0 });
  }

  /** @returns {number} messages waiting */
  depth() {
    return this.#messages.length;
  }

  /** @returns {QueueMessage | null} the head, removed, or null if empty */
  take() {
    return this.#messages.shift() ?? null;
  }

  /**
   * Puts a message back at the tail, keeping its attempt count.
   * @param {QueueMessage} message
   */
  requeue(message) {
    this.#messages.push(message);
  }
}

/** Messages that failed `maxAttempts` times, in the order they died. */
export class DeadLetterQueue {
  /** @type {DeadLetter[]} */
  #entries = [];

  /** @param {DeadLetter} letter parks a dead letter */
  add(letter) {
    this.#entries.push(Object.freeze({ ...letter }));
  }

  /** @returns {DeadLetter[]} a copy, oldest first */
  entries() {
    return [...this.#entries];
  }

  /** @returns {number} */
  size() {
    return this.#entries.length;
  }

  /**
   * Moves every dead letter back to `into` with a fresh attempt budget. Call
   * it after fixing the cause; otherwise the messages simply die again.
   * @param {WorkQueue} into
   * @returns {number} how many were moved
   */
  redrive(into) {
    const count = this.#entries.length;
    for (const letter of this.#entries) into.requeue({ messageId: letter.messageId, body: letter.body, attempts: 0 });
    this.#entries = [];
    return count;
  }
}

/** Delivers messages to a handler with at most `maxAttempts` tries each. */
export class RetryingConsumer {
  #queue;
  #deadLetters;
  #handler;
  #maxAttempts;
  /** @type {string[]} */
  #acked = [];

  /**
   * @param {WorkQueue} queue
   * @param {DeadLetterQueue} deadLetters
   * @param {(message: QueueMessage) => void} handler throw to fail; the error's message becomes the reason.
   *   It must be synchronous: a returned promise is not awaited, so its rejection would count as a success.
   * @param {number} maxAttempts at least 1
   * @throws {RangeError} if `maxAttempts` is less than 1
   */
  constructor(queue, deadLetters, handler, maxAttempts) {
    if (!(maxAttempts >= 1)) throw new RangeError('maxAttempts must be at least 1');
    this.#queue = queue;
    this.#deadLetters = deadLetters;
    this.#handler = handler;
    this.#maxAttempts = maxAttempts;
  }

  /** @returns {Delivery | null} the head message delivered once, or null if the queue is empty */
  processNext() {
    const message = this.#queue.take();
    if (message === null) return null;
    message.attempts += 1;
    try {
      this.#handler({ ...message });
    } catch (error) {
      const reason = error instanceof Error ? error.message : String(error);
      if (message.attempts >= this.#maxAttempts) {
        this.#deadLetters.add({ messageId: message.messageId, body: message.body, reason, attempts: message.attempts });
        return { messageId: message.messageId, outcome: Outcome.DEAD_LETTERED, attempt: message.attempts };
      }
      // Back of the queue, not the front: the messages behind a poison
      // message keep flowing while it waits for its next attempt.
      this.#queue.requeue(message);
      return { messageId: message.messageId, outcome: Outcome.RETRIED, attempt: message.attempts };
    }
    this.#acked.push(message.messageId);
    return { messageId: message.messageId, outcome: Outcome.ACKED, attempt: message.attempts };
  }

  /**
   * Processes until the queue is empty. Always terminates: each message is
   * acked or dead-lettered within `maxAttempts` deliveries.
   * @returns {Delivery[]} every delivery, in order
   */
  drain() {
    const deliveries = [];
    for (let d = this.processNext(); d !== null; d = this.processNext()) deliveries.push(d);
    return deliveries;
  }

  /** @returns {string[]} ids of successfully processed messages, in order */
  acked() {
    return [...this.#acked];
  }
}

/**
 * Runnable demo: a consumer allows each message three attempts. A poison
 * message fails every time and is moved to the dead letter queue with its
 * reason, while the healthy messages behind it are still processed (a
 * failed message goes to the back of the queue). After the bug is "fixed",
 * `redrive` puts the dead letter back with a fresh attempt count and it is
 * processed. Ends with an invalid `maxAttempts`.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/deadletterqueue/dead-letter-queue.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Dead Letter Queue: bounded retries, DLQ, redrive ==');
  const queue = new WorkQueue();
  const dlq = new DeadLetterQueue();
  let poisonFixed = false;
  const consumer = new RetryingConsumer(
    queue,
    dlq,
    (m) => {
      if (m.body.startsWith('poison') && !poisonFixed) throw new Error(`cannot parse ${m.body}`);
    },
    3,
  );
  queue.publish('m1', 'poison {');
  queue.publish('m2', 'hello');
  queue.publish('m3', 'world');
  console.log(`published m1 (poison), m2, m3 -> depth ${queue.depth()}`);
  const deliveries = consumer.drain();
  console.log(`drain() -> ${deliveries.map((d) => `${d.messageId} ${d.outcome} #${d.attempt}`).join(', ')}`);
  console.log(`acked() -> [${consumer.acked().join(', ')}]; queue depth ${queue.depth()}`);
  console.log(`dlq.entries() -> ${JSON.stringify(dlq.entries())}`);
  // After the fix ships, the dead letters are replayed instead of lost.
  poisonFixed = true;
  console.log(`redrive(queue) -> ${dlq.redrive(queue)} message(s); dlq size ${dlq.size()}`);
  console.log(`processNext() -> ${JSON.stringify(consumer.processNext())}`);
  console.log(`processNext() on an empty queue -> ${consumer.processNext()}`);
  try {
    new RetryingConsumer(queue, dlq, () => {}, 0);
  } catch (err) {
    console.log(`maxAttempts 0 -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
