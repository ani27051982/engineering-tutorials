/**
 * Click events through an asynchronous pipeline with at-least-once
 * delivery and deduplication.
 *
 *   redirect -> ClickProducer (in-memory batch) -> ClickBroker (a log, like
 *   a Kafka topic) -> ClickConsumer (dedupe by event id) -> ClickAnalytics
 *
 * - The redirect only appends to an in-memory buffer: it never waits for
 *   the broker, so a slow or broken analytics path cannot slow redirects.
 * - Batches go out when `batchSize` events are buffered or every
 *   `flushIntervalMs`. A failed send is retried with exponential backoff
 *   and full jitter, so a thousand servers do not retry in lockstep.
 * - The buffer is bounded. When the broker is down for long, the oldest
 *   events are dropped and counted: losing some clicks beats running out
 *   of memory and losing the redirect service.
 * - At-least-once: a send whose acknowledgement is lost is retried, so the
 *   broker can hold an event twice, and a consumer that crashes before
 *   committing its offset reads events again. Every event carries a unique
 *   id and the consumer skips ids it has seen, so neither is counted twice.
 *   That needs the seen ids to survive the crash together with the counts
 *   and the offset; here all three live in one process.
 * - Not covered: events in the buffer of an app server that dies (up to one
 *   `flushIntervalMs`, more while the broker is down) are lost.
 * - Event time: each event carries the click's own timestamp, so a click
 *   at 23:59:59 that is processed after midnight still counts for its day.
 * @module clicks
 *
 * @author Animesh Kumar Dubey
 */

import { randomBytes } from 'node:crypto';
import { referrerHost } from './analytics.js';
import { systemClock } from './clock.js';

/**
 * Exponential backoff with full jitter: a random wait in [0, min(max, base * 2^attempt)].
 * @param {number} attempt 0 for the first retry
 * @param {{baseMs?: number, maxMs?: number, rand?: () => number}} [options]
 * @returns {number} ms to wait
 */
export function fullJitterBackoff(attempt, { baseMs = 100, maxMs = 10_000, rand = Math.random } = {}) {
  return Math.floor(rand() * Math.min(maxMs, baseMs * 2 ** attempt));
}

/** Thrown by the broker when it is unavailable. */
export class BrokerUnavailableError extends Error {
  constructor(message = 'broker unavailable') {
    super(message);
    this.name = 'BrokerUnavailableError';
  }
}

/** An append-only log standing in for a Kafka topic, with failure injection. */
export class ClickBroker {
  constructor() {
    this.log = [];
    this.base = 0; // offset of log[0]: how many events trim() has removed
    this.failNext = 0; // next N appends fail before writing
    this.loseAckNext = 0; // next N appends write, then fail (the ack is lost)
    this.appends = 0;
  }

  /** @param {object[]} batch */
  append(batch) {
    this.appends++;
    if (this.failNext > 0) {
      this.failNext--;
      throw new BrokerUnavailableError();
    }
    this.log.push(...batch);
    if (this.loseAckNext > 0) {
      this.loseAckNext--;
      throw new BrokerUnavailableError('timed out waiting for the ack (the batch was written)');
    }
  }

  /** @param {number} offset @param {number} max @returns {object[]} */
  read(offset, max) {
    return this.log.slice(offset - this.base, offset - this.base + max);
  }

  /** @returns {number} the offset the next event will get */
  end() {
    return this.base + this.log.length;
  }

  /**
   * Deletes the events before `offset`, which every consumer has committed.
   * Kafka does this by age or size (retention); without it the log grows
   * with every click for as long as the process runs.
   * @param {number} offset
   */
  trim(offset) {
    if (offset <= this.base) return;
    this.log.splice(0, offset - this.base);
    this.base = offset;
  }
}

/** Runs on every app server: buffers click events and ships them in batches. */
export class ClickProducer {
  /**
   * @param {object} options
   * @param {ClickBroker} options.broker
   * @param {{now(): number}} [options.clock]
   * @param {string} [options.instanceId] makes event ids unique across servers
   * @param {string} [options.bootId] makes them unique across restarts of one server (default: random)
   * @param {number} [options.batchSize=100]
   * @param {number} [options.flushIntervalMs=1000]
   * @param {number} [options.maxBuffer=10000]
   * @param {number} [options.retryBaseMs=100]
   * @param {number} [options.retryMaxMs=10000]
   * @param {() => number} [options.rand] seeded in tests
   */
  constructor({ broker, clock = systemClock, instanceId = 'i0', bootId = randomBytes(6).toString('hex'), batchSize = 100, flushIntervalMs = 1000, maxBuffer = 10_000, retryBaseMs = 100, retryMaxMs = 10_000, rand = Math.random }) {
    Object.assign(this, { broker, clock, instanceId, bootId, batchSize, flushIntervalMs, maxBuffer, retryBaseMs, retryMaxMs, rand });
    this.buffer = [];
    this.seq = 0;
    this.failures = 0; // consecutive
    this.retryAt = 0;
    this.lastFlush = clock.now();
    this.sent = 0;
    this.dropped = 0;
    this.sendErrors = 0;
  }

  /**
   * Called on the redirect path. Never throws, never waits.
   * @param {string} code
   * @param {{referrer?: string|null}} [details]
   */
  record(code, { referrer = null } = {}) {
    // seq starts at 0 in every process. Without the boot id a restarted
    // server would reuse old ids and its clicks would be dropped as duplicates.
    // Only the referrer's host is kept (no query strings with tokens).
    this.buffer.push({ id: `${this.instanceId}-${this.bootId}-${this.seq++}`, code, atMs: this.clock.now(), host: referrerHost(referrer) });
    if (this.buffer.length > this.maxBuffer) {
      this.buffer.shift();
      this.dropped++;
    }
    if (this.buffer.length >= this.batchSize) this.flush();
  }

  /** Flushes if the interval has passed. Call it from a timer (or a virtual clock). */
  tick() {
    const elapsed = this.clock.now() - this.lastFlush;
    if (elapsed >= this.flushIntervalMs || elapsed < 0) this.flush(); // < 0: the clock stepped back
  }

  /**
   * Sends buffered events, one batch at a time, until the buffer is empty
   * or a send fails (then waits out a jittered backoff).
   * @returns {number} events sent by this call
   */
  flush() {
    const now = this.clock.now();
    // A wait longer than the longest backoff means the clock stepped back:
    // do not sit out the step while the buffer fills and drops clicks.
    if (now < this.retryAt && this.retryAt - now <= this.retryMaxMs) return 0;
    this.lastFlush = now;
    let sentNow = 0;
    while (this.buffer.length > 0) {
      const batch = this.buffer.slice(0, this.batchSize);
      try {
        this.broker.append(batch);
      } catch {
        this.sendErrors++;
        this.retryAt = now + fullJitterBackoff(this.failures++, { baseMs: this.retryBaseMs, maxMs: this.retryMaxMs, rand: this.rand });
        return sentNow; // the batch stays buffered and is sent again (at-least-once)
      }
      this.failures = 0;
      this.buffer.splice(0, batch.length);
      this.sent += batch.length;
      sentNow += batch.length;
    }
    return sentNow;
  }

  /** @returns {object} counters for /metrics */
  stats() {
    return { buffered: this.buffer.length, sent: this.sent, dropped: this.dropped, sendErrors: this.sendErrors };
  }
}

/** The stream job: reads the log, drops duplicates, updates the read model. */
export class ClickConsumer {
  /**
   * @param {object} options
   * @param {ClickBroker} options.broker
   * @param {import('./analytics.js').ClickAnalytics} options.analytics
   * @param {number} [options.dedupeWindow=1000000] event ids remembered (production: a keyed state store
   *   with a TTL, saved in one transaction with the counts and the offset)
   */
  constructor({ broker, analytics, dedupeWindow = 1_000_000 }) {
    Object.assign(this, { broker, analytics, dedupeWindow });
    this.offset = 0; // committed
    this.seen = new Set();
    this.order = [];
    this.orderHead = 0;
    this.processed = 0;
    this.duplicates = 0;
    this.errors = 0; // polls cut short because the analytics store failed
  }

  /**
   * Processes up to `max` events from the committed offset. If the analytics
   * store fails, it stops there and the next poll starts with that event.
   * @param {{max?: number, crashBeforeCommit?: boolean}} [options]
   * @returns {number} events done (counted or skipped as duplicates)
   */
  poll({ max = 10_000, crashBeforeCommit = false } = {}) {
    // Trimmed further than we got: go on with the oldest event there is.
    this.offset = Math.max(this.offset, this.broker.base);
    let done = 0;
    for (const e of this.broker.read(this.offset, max)) {
      if (this.seen.has(e.id)) {
        this.duplicates++;
        done++;
        continue;
      }
      try {
        this.analytics.record(e.code, { host: e.host, atMs: e.atMs });
      } catch {
        this.errors++;
        break;
      }
      // Only once the count is stored: the other way round, a failed record()
      // would be skipped as a duplicate on the next poll and the click lost.
      this.#remember(e.id);
      this.processed++;
      done++;
    }
    // Committing AFTER processing is what makes delivery at-least-once.
    if (!crashBeforeCommit) this.offset += done;
    return done;
  }

  #remember(id) {
    this.seen.add(id);
    this.order.push(id);
    if (this.order.length - this.orderHead > this.dedupeWindow) this.seen.delete(this.order[this.orderHead++]);
    // Compact now and then instead of shift(), which is O(n) per call.
    if (this.orderHead > 65_536) {
      this.order = this.order.slice(this.orderHead);
      this.orderHead = 0;
    }
  }

  /** @returns {number} events in the log not yet committed (consumer lag) */
  lag() {
    return this.broker.end() - this.offset;
  }
}
