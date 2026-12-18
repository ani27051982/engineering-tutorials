/**
 * Asynchronous ("Event") invocation: the caller gets `202 Accepted` and a
 * request id at once; the platform keeps the event in an internal queue
 * and runs the function when it can. The rules follow the ones AWS
 * documents for Lambda's asynchronous invocation (numbers configurable):
 *
 * - **Function errors** (the handler threw, timed out, ran out of memory)
 *   are retried `maxRetries` times (2 by default, so 3 attempts), waiting
 *   `retryDelaysMs` between them (about 1 then 2 minutes by default).
 * - **Throttles** are not attempts: the event goes back to the queue and is
 *   tried again with exponential backoff and jitter, for as long as it is
 *   younger than `maxEventAgeMs` (6 hours by default).
 * - An event that runs out of attempts, or gets older than the maximum
 *   age, goes to the **dead-letter destination** with the reason, its
 *   attempts and its age. Nothing is silently lost.
 *
 * Every retry is a new delivery of the same event: the handler must be
 * idempotent (see idempotency.js). `onSuccess` and the DLQ play the roles
 * of on-success and on-failure destinations.
 * @module async
 *
 * @author Animesh Kumar Dubey
 */

import { mulberry32 } from './clock.js';
import { OUTCOME } from './platform.js';

/** A dead-letter destination: failed deliveries, with why they failed. */
export class DeadLetterQueue {
  /** @param {string} name */
  constructor(name) {
    this.name = name;
    this.items = [];
    this.byReason = {};
  }

  /** @param {object} item @param {string} reason */
  add(item, reason) {
    this.items.push({ ...item, reason });
    this.byReason[reason] = (this.byReason[reason] ?? 0) + 1;
  }

  get size() {
    return this.items.length;
  }
}

/**
 * Exponential backoff with equal jitter: half the delay is fixed, half is
 * random, so retries from many events spread out instead of arriving
 * together.
 * @param {number} n retry number, 1 for the first
 * @param {{baseMs: number, capMs: number}} o
 * @param {() => number} rand
 */
export function backoffMs(n, { baseMs, capMs }, rand) {
  const d = Math.min(capMs, baseMs * 2 ** (n - 1));
  return d / 2 + rand() * (d / 2);
}

/** The platform's queue for asynchronous invocations. */
export class AsyncInvoker {
  /**
   * @param {object} o
   * @param {import('./platform.js').Platform} o.platform
   * @param {{now(): number, after: Function, cancel: Function}} o.clock
   * @param {() => number} [o.rand]
   * @param {number} [o.maxRetries]
   * @param {number[]} [o.retryDelaysMs] wait before retry 1, 2, ...
   * @param {number} [o.maxEventAgeMs]
   * @param {{baseMs: number, capMs: number}} [o.throttleBackoff]
   * @param {(entry: object, report: object) => void} [o.onSuccess]
   * @param {DeadLetterQueue} [o.dlq]
   */
  constructor({
    platform, clock, rand = mulberry32(3), maxRetries = 2, retryDelaysMs = [60_000, 120_000], maxEventAgeMs = 6 * 3_600_000,
    throttleBackoff = { baseMs: 1000, capMs: 300_000 }, onSuccess = null, dlq = new DeadLetterQueue('async.dlq'),
  }) {
    Object.assign(this, { platform, clock, rand, maxRetries, retryDelaysMs, maxEventAgeMs, throttleBackoff, onSuccess, dlq });
    this.waiting = 0;
    this.inFlight = 0;
    this.timers = new Set();
    this.stats = { accepted: 0, succeeded: 0, retries: 0, throttleRetries: 0, deadLettered: 0, attemptsHistogram: {} };
  }

  /**
   * Accepts an event (the 202). The first attempt starts at once.
   * @param {string} functionName
   * @param {object} event
   * @param {{requestId?: string}} [opts]
   * @returns {string} the request id
   */
  invoke(functionName, event, { requestId } = {}) {
    this.platform.fn(functionName); // unknown function: throw now, not later
    const entry = { requestId: requestId ?? this.platform.makeId(), functionName, event, enqueuedAt: this.clock.now(), attempts: 0, throttles: 0 };
    this.stats.accepted++;
    this.waiting++;
    this.#dispatch(entry);
    return entry.requestId;
  }

  /** @returns {number} events accepted and not yet finished (waiting or running) */
  get depth() {
    return this.waiting + this.inFlight;
  }

  /** Cancels pending retries (server shutdown). */
  stop() {
    for (const t of this.timers) this.clock.cancel(t);
    this.timers.clear();
  }

  #later(ms, fn) {
    const t = this.clock.after(ms, () => {
      this.timers.delete(t);
      fn();
    });
    this.timers.add(t);
  }

  #age(entry) {
    return this.clock.now() - entry.enqueuedAt;
  }

  #deadLetter(entry, reason, report) {
    this.waiting--;
    this.stats.deadLettered++;
    this.dlq.add({
      requestId: entry.requestId, functionName: entry.functionName, event: entry.event, attempts: entry.attempts, throttles: entry.throttles,
      ageMs: Math.round(this.#age(entry)), lastError: report?.error ?? null, lastOutcome: report?.outcome ?? null,
    }, reason);
  }

  /** Schedules the next try, or dead-letters the event if it would be too old by then. */
  #retryIn(entry, ms, report) {
    if (this.#age(entry) + ms > this.maxEventAgeMs) return this.#deadLetter(entry, 'MaxEventAgeExceeded', report);
    this.#later(ms, () => this.#dispatch(entry));
  }

  #dispatch(entry) {
    if (this.#age(entry) > this.maxEventAgeMs) return this.#deadLetter(entry, 'MaxEventAgeExceeded', null);
    this.waiting--;
    this.inFlight++;
    this.platform.invoke(entry.functionName, entry.event, { requestId: entry.requestId, source: 'async', attempt: entry.attempts + 1, arrivedAt: this.clock.now() }, (r) => {
      this.inFlight--;
      this.waiting++;
      if (r.outcome === OUTCOME.OK) {
        this.waiting--;
        entry.attempts++;
        this.stats.succeeded++;
        this.stats.attemptsHistogram[entry.attempts] = (this.stats.attemptsHistogram[entry.attempts] ?? 0) + 1;
        this.onSuccess?.(entry, r);
        return;
      }
      if (r.outcome === OUTCOME.THROTTLED) {
        entry.throttles++;
        this.stats.throttleRetries++;
        return this.#retryIn(entry, backoffMs(entry.throttles, this.throttleBackoff, this.rand), r);
      }
      entry.attempts++;
      if (entry.attempts > this.maxRetries) return this.#deadLetter(entry, 'RetriesExhausted', r);
      this.stats.retries++;
      const delay = this.retryDelaysMs[Math.min(entry.attempts - 1, this.retryDelaysMs.length - 1)];
      this.#retryIn(entry, delay, r);
    });
  }
}
