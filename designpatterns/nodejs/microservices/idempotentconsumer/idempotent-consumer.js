/**
 * Idempotent Consumer: process each message once, even if it arrives twice.
 *
 * Brokers deliver *at least once*: a consumer that crashes before
 * acknowledging, or an acknowledgement lost on the network, makes the broker
 * send the same message again. The consumer therefore remembers the ids it
 * has processed and skips a message whose id it already knows. Two details
 * make or break it:
 *
 * 1. **Same transaction.** The id is recorded in the *same* transaction as the
 *    side effect. Record it first and a failing effect is lost
 *    ({@link RecordFirstConsumer} shows that bug); record it after, in a
 *    separate step, and a crash in between processes the message twice.
 * 2. **Bounded memory.** Ids are forgotten `retentionMs` after they were
 *    processed (injected clock). The window must be longer than the broker's
 *    longest redelivery delay, because a later duplicate is processed again.
 *
 * (The outbox lesson has a minimal de-duplicating consumer; this lesson adds
 * the transaction and the retention window.)
 *
 * @module microservices/idempotentconsumer/idempotent-consumer
 *
 * @author Animesh Kumar Dubey
 */

/** A delivered message: an id chosen by the sender and a body. */
export class Message {
  /** @param {string} messageId @param {string} body */
  constructor(messageId, body) {
    this.messageId = messageId;
    this.body = body;
    Object.freeze(this);
  }
}

/** Writes staged by a handler; they become visible only on commit. */
export class ConsumerTransaction {
  #committed;
  /** @type {Map<string, number>} */
  #writes = new Map();

  /** @param {Map<string, number>} committed read through to this; never written here */
  constructor(committed) {
    this.#committed = committed;
  }

  /**
   * @param {string} key
   * @returns {number} the value as this transaction sees it (0 if absent)
   */
  get(key) {
    return this.#writes.get(key) ?? this.#committed.get(key) ?? 0;
  }

  /**
   * Stages `key = value`.
   * @param {string} key @param {number} value
   */
  put(key, value) {
    this.#writes.set(key, value);
  }

  /** @returns {Map<string, number>} a copy of the staged writes (the consumer commits them) */
  writes() {
    return new Map(this.#writes);
  }
}

/**
 * Performs the side effect through the transaction; throw to fail. It must be
 * synchronous: a returned promise is not awaited, so its rejection would go
 * unnoticed and the message would count as handled.
 * @callback MessageHandler
 * @param {Message} message
 * @param {ConsumerTransaction} tx
 * @returns {void}
 */

/** Runs the handler at most once per message id within the retention window. */
export class IdempotentMessageConsumer {
  #handler;
  #clock;
  #retentionMs;
  /** @type {Map<string, number>} the consumer's own data (e.g. account balances) */
  #state = new Map();
  /**
   * id -> processed-at, in insertion (= processing) order. Times only grow,
   * so the oldest entries are at the front and expiry stops at the first
   * id that is still fresh.
   * @type {Map<string, number>}
   */
  #processed = new Map();
  #duplicates = 0;

  /**
   * @param {MessageHandler} handler
   * @param {() => number} clock current time in ms
   * @param {number} retentionMs how long a processed id is remembered
   * @throws {RangeError} if `retentionMs` is not positive
   */
  constructor(handler, clock, retentionMs) {
    if (!(retentionMs > 0)) throw new RangeError('retentionMs must be positive');
    this.#handler = handler;
    this.#clock = clock;
    this.#retentionMs = retentionMs;
  }

  /**
   * Processes `message` unless its id was seen. If the handler throws, none of
   * its writes are kept, the id is not recorded and the error propagates, so a
   * redelivery tries again.
   * @param {Message} message
   * @returns {boolean} true if processed, false for a duplicate
   */
  handle(message) {
    this.#forgetExpired();
    if (this.#processed.has(message.messageId)) {
      this.#duplicates += 1;
      return false;
    }
    const tx = new ConsumerTransaction(this.#state);
    this.#handler(message, tx);
    // Commit: the effect and the id in one step. A real service does this in
    // one database transaction (a processed_messages table next to its data).
    for (const [key, value] of tx.writes()) this.#state.set(key, value);
    this.#processed.set(message.messageId, this.#clock());
    return true;
  }

  /**
   * @param {string} key
   * @returns {number} the committed value (0 if absent)
   */
  value(key) {
    return this.#state.get(key) ?? 0;
  }

  /** @returns {number} ids currently remembered (after forgetting expired ones) */
  remembered() {
    this.#forgetExpired();
    return this.#processed.size;
  }

  /** @returns {number} duplicate deliveries skipped so far */
  duplicates() {
    return this.#duplicates;
  }

  #forgetExpired() {
    const now = this.#clock();
    for (const [id, processedAt] of this.#processed) {
      if (now - processedAt < this.#retentionMs) break; // exactly retentionMs old is forgotten
      this.#processed.delete(id);
    }
  }
}

/**
 * DO NOT COPY: records the id *before* the side effect.
 *
 * If the handler fails after the id was recorded, the broker redelivers the
 * message, this consumer sees a known id and skips it: the effect is lost for
 * good. Kept so the tests can show the bug next to the fix.
 */
export class RecordFirstConsumer {
  #handler;
  /** @type {Map<string, number>} */
  #state = new Map();
  /** @type {Set<string>} */
  #processed = new Set();

  /** @param {MessageHandler} handler */
  constructor(handler) {
    this.#handler = handler;
  }

  /**
   * Records the id, then runs the handler (the wrong order).
   * @param {Message} message
   * @returns {boolean}
   */
  handle(message) {
    if (this.#processed.has(message.messageId)) return false;
    this.#processed.add(message.messageId); // BUG: recorded before the effect succeeded
    const tx = new ConsumerTransaction(this.#state);
    this.#handler(message, tx);
    for (const [key, value] of tx.writes()) this.#state.set(key, value);
    return true;
  }

  /**
   * @param {string} key
   * @returns {number} the committed value (0 if absent)
   */
  value(key) {
    return this.#state.get(key) ?? 0;
  }
}

/**
 * Runnable demo: a billing consumer that adds `account:amount` messages to
 * balances. A redelivered message id is skipped, so the balance is charged
 * once. A handler that throws commits nothing (neither the effect nor the
 * id), so the retry is processed normally. Ids are remembered only for the
 * retention window; a fake clock moves past it. Ends with the
 * `RecordFirstConsumer` bug, which loses a payment after a failed attempt.
 *
 * Run from `designpatterns/nodejs`:
 *
 *     node microservices/idempotentconsumer/idempotent-consumer.js
 *
 * Importing this module (tests, other lessons) does not run it.
 */
function main() {
  console.log('== Idempotent Consumer: de-duplication with a retention window ==');
  let now = 0;
  let failNext = false;
  const handler = (message, tx) => {
    const [account, amount] = message.body.split(':');
    tx.put(account, tx.get(account) + Number(amount));
    // Fails after writing into the transaction: those writes must be discarded.
    if (failNext) {
      failNext = false;
      throw new Error('ledger unavailable');
    }
  };
  const billing = new IdempotentMessageConsumer(handler, () => now, 60_000);
  const deliver = (label, message, consumer = billing) => {
    try {
      const processed = consumer.handle(message);
      console.log(`${label} handle(${message.messageId} ${message.body}) -> ${processed}; acct-1 ${consumer.value('acct-1')}`);
    } catch (err) {
      console.log(`${label} handle(${message.messageId} ${message.body}) -> error: ${err.message}; acct-1 ${consumer.value('acct-1')}`);
    }
  };
  deliver('t=0', new Message('m1', 'acct-1:500'));
  // At-least-once delivery: the broker sends m1 again.
  deliver('t=0', new Message('m1', 'acct-1:500'));
  failNext = true;
  deliver('t=10', new Message('m2', 'acct-1:250'));
  deliver('t=10 retry', new Message('m2', 'acct-1:250'));
  console.log(`duplicates() -> ${billing.duplicates()}, remembered() -> ${billing.remembered()}`);
  now = 60_000;
  // m1 is exactly retentionMs old, so it is forgotten and would be processed again.
  console.log(`t=60000 remembered() -> ${billing.remembered()} (m1 dropped after the retention window)`);

  failNext = true;
  const buggy = new RecordFirstConsumer(handler);
  deliver('RecordFirstConsumer', new Message('m9', 'acct-1:700'), buggy);
  deliver('RecordFirstConsumer retry', new Message('m9', 'acct-1:700'), buggy);
  console.log('RecordFirstConsumer marked m9 done before the failure, so the 700 is lost');
  try {
    new IdempotentMessageConsumer(handler, () => now, 0);
  } catch (err) {
    console.log(`retentionMs 0 -> error: ${err.name}: ${err.message}`);
  }
}

if (process.argv[1] === import.meta.filename) main();
