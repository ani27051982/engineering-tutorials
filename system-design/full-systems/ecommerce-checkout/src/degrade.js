/**
 * Graceful degradation: keep checkout, drop the extras.
 *
 * The web tier has a fixed number of request slots (worker threads,
 * connections to the backends, memory). Product pages call a
 * recommendations service that holds a slot for a few hundred
 * milliseconds. When the payment processor slows down, every pay request
 * holds its slot much longer, the pool runs out, and checkout requests
 * are refused with 503 while recommendation calls keep using slots: the
 * least important feature starves the most important one.
 *
 * The `Degrader` watches the pool's average use over the last second.
 * Above the high-water mark (70%) it turns
 * recommendations off (the page shows a cached "popular items" list,
 * which costs no slot); once utilization is under the low-water mark
 * (50%) and `holdMs` have passed since the last high reading it turns
 * them back on (hysteresis, so it does not flap). Checkout never
 * degrades.
 * @module degrade
 *
 * Author: Animesh Kumar Dubey
 */

/**
 * A counting semaphore without a queue: no slot, no service (503). It
 * also keeps the time-weighted average of slots in use since the last
 * `takeAverage()`, which is what the degrader looks at (a peak would
 * react to every random burst).
 */
export class SlotPool {
  /** @param {number} size @param {{now(): number}} [clock] */
  constructor(size, clock = { now: () => 0 }) {
    this.size = size;
    this.clock = clock;
    this.inUse = 0;
    this.rejected = 0;
    this.acquired = 0;
    this.area = 0;
    this.lastT = clock.now();
    this.since = this.lastT;
  }

  #account() {
    const now = this.clock.now();
    this.area += this.inUse * (now - this.lastT);
    this.lastT = now;
  }

  /** @returns {boolean} */
  acquire() {
    if (this.inUse >= this.size) {
      this.rejected++;
      return false;
    }
    this.#account();
    this.inUse++;
    this.acquired++;
    return true;
  }

  release() {
    this.#account();
    this.inUse = Math.max(0, this.inUse - 1);
  }

  /** Average slots in use since the last call. */
  takeAverage() {
    this.#account();
    const span = this.lastT - this.since;
    const avg = span > 0 ? this.area / span : this.inUse;
    this.area = 0;
    this.since = this.lastT;
    return avg;
  }
}

export class Degrader {
  /**
   * @param {object} o
   * @param {{now(): number}} o.clock
   * @param {SlotPool} o.pool
   * @param {boolean} [o.enabled]
   * @param {number} [o.highWater] utilization that turns recommendations off
   * @param {number} [o.lowWater]
   * @param {number} [o.holdMs] stay degraded at least this long after the last high reading
   * @param {number} [o.intervalMs] how often utilization is checked
   */
  constructor({ clock, pool, enabled = true, highWater = 0.7, lowWater = 0.5, holdMs = 10_000, intervalMs = 1000 }) {
    Object.assign(this, { clock, pool, enabled, highWater, lowWater, holdMs, intervalMs });
    this.level = 0; // 0: everything on, 1: recommendations off
    this.lastCheck = -Infinity;
    this.lastHigh = -Infinity;
    this.lastUtil = 0;
    this.stats = { transitions: 0, degradedMs: 0, recsServed: 0, recsShed: 0, recsDegraded: 0 };
    this.since = null;
    this.manual = null;
  }

  /** Checks utilization at most once per interval (no timer needed). */
  check() {
    const now = this.clock.now();
    if (now - this.lastCheck < this.intervalMs) return this.level;
    this.lastCheck = now;
    const util = this.pool.takeAverage() / this.pool.size;
    this.lastUtil = util;
    if (util >= this.highWater) this.lastHigh = now;
    let level = this.level;
    if (this.manual !== null) level = this.manual;
    else if (!this.enabled) level = 0;
    else if (util >= this.highWater) level = 1;
    else if (this.level === 1 && util <= this.lowWater && now - this.lastHigh >= this.holdMs) level = 0;
    if (level !== this.level) {
      this.stats.transitions++;
      if (level === 1) this.since = now;
      else if (this.since !== null) {
        this.stats.degradedMs += now - this.since;
        this.since = null;
      }
      this.level = level;
    }
    return this.level;
  }

  /** Forces a level (an operator's switch); null returns to automatic. */
  force(level) {
    this.manual = level;
    this.lastCheck = -Infinity;
    this.check();
  }

  /** @returns {boolean} may this page call the recommendations service */
  allowRecommendations() {
    return this.check() === 0;
  }
}
