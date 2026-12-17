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
 *   id and the consumer skips ids it has seen, so totals stay exact.
 * - Event time: each event carries the click's own timestamp, so a click
 *   at 23:59:59 that is processed after midnight still counts for its day.
 * @module clicks
 *
 * @author Animesh Kumar Dubey
 */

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
    return this.log.slice(offset, offset + max);
  }
}

/** Runs on every app server: buffers click events and ships them in batches. */
export class ClickProducer {
  /**
   * @param {object} options
   * @param {ClickBroker} options.broker
   * @param {{now(): number}} [options.clock]
   * @param {string} [options.instanceId] makes event ids unique across servers
   * @param {number} [options.batchSize=100]
   * @param {number} [options.flushIntervalMs=1000]
   * @param {number} [options.maxBuffer=10000]
   * @param {number} [options.retryBaseMs=100]
   * @param {number} [options.retryMaxMs=10000]
   * @param {() => number} [options.rand] seeded in tests
   */
  constructor({ broker, clock = systemClock, instanceId = 'i0', batchSize = 100, flushIntervalMs = 1000, maxBuffer = 10_000, retryBaseMs = 100, retryMaxMs = 10_000, rand = Math.random }) {
    Object.assign(this, { broker, clock, instanceId, batchSize, flushIntervalMs, maxBuffer, retryBaseMs, retryMaxMs, rand });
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
    // Only the referrer's host is kept (no query strings with tokens).
    this.buffer.push({ id: `${this.instanceId}-${this.seq++}`, code, atMs: this.clock.now(), host: referrerHost(referrer) });
    if (this.buffer.length > this.maxBuffer) {
      this.buffer.shift();
      this.dropped++;
    }
    if (this.buffer.length >= this.batchSize) this.flush();
  }

  /** Flushes if the interval has passed. Call it from a timer (or a virtual clock). */
  tick() {
    if (this.clock.now() - this.lastFlush >= this.flushIntervalMs) this.flush();
  }

  /**
   * Sends buffered events, one batch at a time, until the buffer is empty
   * or a send fails (then waits out a jittered backoff).
   * @returns {number} events sent by this call
   */
  flush() {
    const now = this.clock.now();
    if (now < this.retryAt) return 0;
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
   * @param {number} [options.dedupeWindow=1000000] event ids remembered (production: a keyed state store with a TTL)
   */
  constructor({ broker, analytics, dedupeWindow = 1_000_000 }) {
    Object.assign(this, { broker, analytics, dedupeWindow });
    this.offset = 0; // committed
    this.seen = new Set();
    this.order = [];
    this.orderHead = 0;
    this.processed = 0;
    this.duplicates = 0;
  }

  /**
   * Processes up to `max` events from the committed offset.
   * @param {{max?: number, crashBeforeCommit?: boolean}} [options]
   * @returns {number} events read
   */
  poll({ max = 10_000, crashBeforeCommit = false } = {}) {
    const events = this.broker.read(this.offset, max);
    for (const e of events) {
      if (this.seen.has(e.id)) {
        this.duplicates++;
        continue;
      }
      this.#remember(e.id);
      this.analytics.record(e.code, { host: e.host, atMs: e.atMs });
      this.processed++;
    }
    // Committing AFTER processing is what makes delivery at-least-once.
    if (!crashBeforeCommit) this.offset += events.length;
    return events.length;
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
    return this.broker.log.length - this.offset;
  }
}
