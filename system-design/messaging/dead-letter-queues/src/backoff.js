/**
 * Exponential backoff with jitter, and a token bucket.
 *
 * `step = min(cap, base * 2^(attempt - 1))`, then one of:
 *
 *   none          step                       every client retries at the same instant
 *   full          random(0, step)            the widest spread, the lowest peak
 *   equal         step/2 + random(0, step/2)  never retries "too soon"
 *   decorrelated  min(cap, random(base, 3 * previous))   (from the AWS Architecture Blog)
 *
 * Retry tiers (5 s, 1 m, 10 m) use fixed delays per tier on purpose: a
 * tier is a FIFO topic, and a fixed delay keeps "due time" in the same
 * order as the log, so the tier consumer only ever waits for its head.
 * @module backoff
 *
 * Author: Animesh Kumar Dubey
 */

export const JITTERS = Object.freeze(['none', 'full', 'equal', 'decorrelated']);

/**
 * @param {number} attempt 1 for the first retry
 * @param {{baseMs: number, capMs: number, jitter?: string}} policy
 * @param {() => number} rand uniform in [0, 1)
 * @param {number} [previousMs] the last delay (decorrelated jitter only)
 * @returns {number} milliseconds to wait
 */
export function backoffMs(attempt, { baseMs, capMs, jitter = 'full' }, rand, previousMs = baseMs) {
  if (!Number.isInteger(attempt) || attempt < 1) throw new RangeError('attempt starts at 1');
  const step = Math.min(capMs, baseMs * 2 ** (attempt - 1));
  switch (jitter) {
    case 'none':
      return step;
    case 'full':
      return rand() * step;
    case 'equal':
      return step / 2 + (rand() * step) / 2;
    case 'decorrelated':
      return Math.min(capMs, baseMs + rand() * Math.max(0, previousMs * 3 - baseMs));
    default:
      throw new RangeError(`unknown jitter ${jitter}`);
  }
}

/**
 * A token bucket on any clock: `take(fn)` runs fn now if a token is free,
 * otherwise when the next one is. Used to rate-limit a redrive so it
 * cannot overload the downstream it replays into.
 */
export class TokenBucket {
  /**
   * @param {{now(): number, after(ms: number, fn: () => void): object}} clock
   * @param {number} ratePerSec Infinity for no limit
   * @param {number} [burst] tokens that may be spent at once
   */
  constructor(clock, ratePerSec, burst = 1) {
    if (!(ratePerSec > 0)) throw new RangeError('rate must be positive');
    this.clock = clock;
    this.rate = ratePerSec;
    this.interval = 1000 / ratePerSec;
    this.burst = burst;
    this.next = -Infinity;
  }

  /** @param {() => void} fn @returns {boolean} true if it ran at once */
  take(fn) {
    if (this.rate === Infinity) {
      fn();
      return true;
    }
    const now = this.clock.now();
    const t = Math.max(this.next, now - (this.burst - 1) * this.interval);
    this.next = t + this.interval;
    if (t <= now) {
      fn();
      return true;
    }
    this.clock.after(t - now, fn);
    return false;
  }
}
