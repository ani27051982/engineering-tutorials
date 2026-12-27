/**
 * The building blocks a BFF uses to call many services at once without
 * becoming the slowest of them, or the thing that knocks them over:
 *
 *   withDeadline      race a promise against a timer (per-call deadline)
 *   Budget            the overall time a screen may take; calls get min(own, remaining)
 *   Singleflight      identical calls in flight at the same time share one call
 *   TtlCache          short-lived shared cache (LRU + TTL, never caches errors)
 *   ConcurrencyLimiter bulkhead: at most N calls in flight to one downstream
 *   CircuitBreaker    stop calling a downstream that keeps failing; probe later
 *   RetryBudget       retries at most ~10% of calls, so retries cannot storm
 *   fullJitter        randomised exponential backoff
 *
 * All of them take a `timers` object (clock.js), so they run on real time
 * in the server and on virtual time in tests and the simulation.
 * @module resilience
 *
 * @author Animesh Kumar Dubey
 */

import { DownstreamError } from './errors.js';

/**
 * Rejects with a `deadline` DownstreamError if `promise` has not settled
 * within `ms`. The promise itself is not cancelled (pass an AbortSignal to
 * the work for that); its late result or error is absorbed.
 * @template T
 * @param {Promise<T>} promise
 * @param {number} ms
 * @param {{setTimeout: Function, clearTimeout: Function}} timers
 * @param {string} [what]
 * @returns {Promise<T>}
 */
export function withDeadline(promise, ms, timers, what = 'call') {
  if (!(ms > 0)) {
    promise.catch(() => {});
    return Promise.reject(new DownstreamError('deadline', `${what}: no time left in the budget`));
  }
  let handle;
  const timeout = new Promise((_, reject) => {
    handle = timers.setTimeout(() => reject(new DownstreamError('deadline', `${what}: deadline of ${Math.round(ms)} ms exceeded`)), ms);
  });
  return Promise.race([promise, timeout]).finally(() => timers.clearTimeout(handle));
}

/** The time budget of one request: every call gets min(its own deadline, what is left). */
export class Budget {
  /** @param {{now(): number}} timers @param {number} totalMs */
  constructor(timers, totalMs) {
    this.timers = timers;
    this.totalMs = totalMs;
    this.start = timers.now();
    this.end = this.start + totalMs;
  }

  /** @returns {number} ms left (may be <= 0) */
  remaining() {
    return this.end - this.timers.now();
  }

  /** @param {number} callMs @returns {number} the deadline for one call */
  deadlineFor(callMs) {
    return Math.min(callMs, this.remaining());
  }

  /** @returns {number} ms since the request started */
  elapsed() {
    return this.timers.now() - this.start;
  }
}

/**
 * Coalesces identical concurrent calls: the first caller (the leader) runs
 * the work, everyone who asks for the same key while it is in flight gets
 * the same promise. The key is forgotten as soon as the call settles, so a
 * failure is never remembered (the next caller tries again).
 */
export class Singleflight {
  constructor() {
    this.inflight = new Map();
    this.leaders = 0;
    this.coalesced = 0;
  }

  /**
   * @template T
   * @param {string} key
   * @param {() => Promise<T>} fn
   * @returns {{promise: Promise<T>, shared: boolean}}
   */
  do(key, fn) {
    const existing = this.inflight.get(key);
    if (existing) {
      this.coalesced++;
      return { promise: existing, shared: true };
    }
    this.leaders++;
    const promise = (async () => {
      try {
        return await fn();
      } finally {
        this.inflight.delete(key);
      }
    })();
    this.inflight.set(key, promise);
    return { promise, shared: false };
  }

  /** @param {string} key @returns {boolean} */
  has(key) {
    return this.inflight.has(key);
  }
}

/**
 * A small LRU cache with a TTL per entry. Entries carry an optional
 * `version` (from the downstream) so a reader holding a read-your-writes
 * token can tell that a cached entry is older than its own write. An entry
 * is never replaced by an older version: a slow read that started before a
 * write may well land after a fast one that started after it.
 */
export class TtlCache {
  /** @param {{now(): number}} timers @param {{maxEntries?: number}} [options] */
  constructor(timers, { maxEntries = 10_000 } = {}) {
    this.timers = timers;
    this.maxEntries = maxEntries;
    this.map = new Map();
    this.hits = 0;
    this.misses = 0;
    this.evictions = 0;
  }

  /** @returns {object|undefined} the entry under `key` if it has not expired */
  #live(key) {
    const e = this.map.get(key);
    return e && e.expiresAt > this.timers.now() ? e : undefined;
  }

  /** @param {string} key @returns {{value: unknown, version: number|undefined, storedAt: number}|undefined} */
  get(key) {
    const e = this.#live(key);
    if (!e || e.invalidated) {
      if (!e) this.map.delete(key);
      this.misses++;
      return undefined;
    }
    this.map.delete(key); // refresh LRU position
    this.map.set(key, e);
    this.hits++;
    return e;
  }

  /** @param {string} key @param {unknown} value @param {number} ttlMs @param {number} [version] */
  set(key, value, ttlMs, version) {
    if (!(ttlMs > 0) || this.#live(key)?.version > version) return; // false when either has no version
    this.#store(key, { value, version, storedAt: this.timers.now(), expiresAt: this.timers.now() + ttlMs });
  }

  /**
   * Drops a copy that is older than a write just made (`version`), and
   * remembers that version for `ttlMs`, so that a read which was already in
   * flight before the write cannot put the old copy back.
   * @param {string} key @param {number} version @param {number} ttlMs
   */
  invalidate(key, version, ttlMs) {
    if (!(ttlMs > 0) || this.#live(key)?.version >= version) return;
    this.#store(key, { invalidated: true, value: undefined, version, storedAt: this.timers.now(), expiresAt: this.timers.now() + ttlMs });
  }

  #store(key, entry) {
    this.map.delete(key); // to the end: most recently used
    this.map.set(key, entry);
    while (this.map.size > this.maxEntries) {
      this.map.delete(this.map.keys().next().value);
      this.evictions++;
    }
  }

  get size() {
    return this.map.size;
  }
}

/**
 * A bulkhead: at most `maxInFlight` calls to one downstream from this BFF
 * instance, at most `maxQueue` more waiting; anything beyond is refused at
 * once with an `overloaded` error. A slow downstream can then take only its
 * own share of the BFF's sockets and memory, and it gets a bounded number
 * of requests instead of an ever-growing pile while it is sick.
 */
export class ConcurrencyLimiter {
  /** @param {{maxInFlight: number, maxQueue?: number}} options */
  constructor({ maxInFlight, maxQueue = 0 }) {
    this.maxInFlight = maxInFlight;
    this.maxQueue = maxQueue;
    this.inFlight = 0;
    this.queue = [];
    this.rejected = 0;
    this.peakInFlight = 0;
  }

  /**
   * @param {AbortSignal} [signal] if it aborts while waiting, the place is given back
   * @returns {Promise<() => void>} resolves with a release function
   */
  acquire(signal) {
    if (this.inFlight < this.maxInFlight) {
      this.inFlight++;
      this.peakInFlight = Math.max(this.peakInFlight, this.inFlight);
      return Promise.resolve(this.#releaser());
    }
    if (this.queue.length >= this.maxQueue) {
      this.rejected++;
      return Promise.reject(new DownstreamError('overloaded', `concurrency limit of ${this.maxInFlight} reached`));
    }
    return new Promise((resolve, reject) => {
      const waiter = { resolve, reject };
      this.queue.push(waiter);
      signal?.addEventListener('abort', () => {
        const i = this.queue.indexOf(waiter);
        if (i >= 0) {
          this.queue.splice(i, 1);
          reject(new DownstreamError('deadline', 'gave up waiting for a concurrency slot'));
        }
      }, { once: true });
    });
  }

  #releaser() {
    let done = false;
    return () => {
      if (done) return;
      done = true;
      const next = this.queue.shift();
      if (next) next.resolve(this.#releaser()); // hand the slot over
      else this.inFlight--;
    };
  }
}

/**
 * A circuit breaker over a sliding window of the last `window` calls.
 * closed -> open when at least `minCalls` were seen and the failure ratio
 * reaches `failureRatio`; open -> half_open after `openMs`; half_open lets
 * `probes` calls through: one success closes it, one failure opens it again.
 * Every change of state starts a new `generation`; the answer of a call that
 * went out in an earlier one says nothing about now and is ignored (without
 * that, one slow call from before the trip could close a half-open breaker).
 */
export class CircuitBreaker {
  /**
   * @param {{now(): number}} timers
   * @param {{window?: number, minCalls?: number, failureRatio?: number, openMs?: number, probes?: number}} [options]
   */
  constructor(timers, { window = 20, minCalls = 10, failureRatio = 0.5, openMs = 2000, probes = 1 } = {}) {
    Object.assign(this, { timers, window, minCalls, failureRatio, openMs, probes });
    this.state = 'closed';
    this.results = [];
    this.openedAt = 0;
    this.probesInFlight = 0;
    this.generation = 0;
    this.opened = 0;
    this.shortCircuited = 0;
  }

  /** @returns {boolean} whether a call may go out now */
  allow() {
    if (this.state === 'open' && this.timers.now() - this.openedAt >= this.openMs) {
      this.state = 'half_open';
      this.generation++;
      this.probesInFlight = 0;
    }
    if (this.state === 'closed') return true;
    if (this.state === 'half_open' && this.probesInFlight < this.probes) {
      this.probesInFlight++;
      return true;
    }
    this.shortCircuited++;
    return false;
  }

  /**
   * @param {boolean} ok
   * @param {number} [generation] what `generation` was right after allow() let the call out
   */
  record(ok, generation = this.generation) {
    if (generation !== this.generation) return; // from before the last change of state
    if (this.state === 'half_open') {
      this.probesInFlight = Math.max(0, this.probesInFlight - 1);
      if (ok) {
        this.state = 'closed';
        this.generation++;
        this.results = [];
      } else this.#open();
      return;
    }
    if (this.state !== 'closed') return;
    this.results.push(ok);
    if (this.results.length > this.window) this.results.shift();
    const failures = this.results.filter((r) => !r).length;
    if (this.results.length >= this.minCalls && failures / this.results.length >= this.failureRatio) this.#open();
  }

  #open() {
    this.state = 'open';
    this.generation++;
    this.openedAt = this.timers.now();
    this.results = [];
    this.opened++;
  }
}

/**
 * Retry budget (token bucket): every first attempt earns `ratio` of a
 * token, every retry spends one, at most `max` saved. With ratio 0.1,
 * retries add at most ~10% load however bad things get, so a downstream
 * that is failing does not receive 2x or 3x its normal traffic (a retry
 * storm) exactly when it can least take it.
 */
export class RetryBudget {
  /** @param {{ratio?: number, max?: number}} [options] */
  constructor({ ratio = 0.1, max = 10 } = {}) {
    this.ratio = ratio;
    this.max = max;
    this.tokens = max;
    this.denied = 0;
  }

  /** Called for every first attempt. */
  deposit() {
    this.tokens = Math.min(this.max, this.tokens + this.ratio);
  }

  /** @returns {boolean} true if a retry may go out (and spends a token) */
  withdraw() {
    if (this.tokens >= 1) {
      this.tokens -= 1;
      return true;
    }
    this.denied++;
    return false;
  }
}

/**
 * "Full jitter" backoff: uniform in [0, base * 2^attempt], capped.
 * @param {number} attempt 0 for the first retry
 * @param {() => number} rand
 * @param {{baseMs?: number, capMs?: number}} [options]
 * @returns {number}
 */
export function fullJitter(attempt, rand, { baseMs = 10, capMs = 200 } = {}) {
  return rand() * Math.min(capMs, baseMs * 2 ** attempt);
}
