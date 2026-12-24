/**
 * Loads results from the database without letting a wave of invalidations
 * become a wave of queries:
 *
 * - one load per key at a time; later callers wait for the same one;
 * - at most `maxLoads` loads at once over all keys; the rest queue here,
 *   where a waiting load is still shared, instead of in the database.
 *
 * The lesson "stampede protection" covers leases and single-flight across
 * many servers. This is the one-process part that this cache needs.
 * @module loader
 *
 * @author Animesh Kumar Dubey
 */

/** Coalesced and capped loads. */
export class Loader {
  /** @param {{maxLoads?: number, coalesce?: boolean}} [o] `coalesce: false` exists to show the damage */
  constructor({ maxLoads = 4, coalesce = true } = {}) {
    Object.assign(this, { maxLoads, coalesce });
    this.running = 0;
    this.queue = [];
    this.inFlight = new Map(); // key -> promise
    this.stats = { peakQueue: 0 };
  }

  /**
   * @template T
   * @param {string} key
   * @param {() => Promise<T>} fn runs once a load slot is free
   * @returns {{shared: boolean, result: Promise<T>}}
   */
  load(key, fn) {
    const existing = this.coalesce ? this.inFlight.get(key) : undefined;
    if (existing) return { shared: true, result: existing };
    const result = this.#run(fn).finally(() => {
      if (this.inFlight.get(key) === result) this.inFlight.delete(key);
    });
    this.inFlight.set(key, result);
    return { shared: false, result };
  }

  /** @returns {boolean} true while a load for this key is waiting or running */
  has(key) {
    return this.inFlight.has(key);
  }

  async #run(fn) {
    if (this.running < this.maxLoads) this.running++;
    else {
      const turn = new Promise((resolve) => this.queue.push(resolve));
      this.stats.peakQueue = Math.max(this.stats.peakQueue, this.queue.length);
      await turn;
    }
    try {
      return await fn();
    } finally {
      const next = this.queue.shift();
      if (next) next();
      else this.running--;
    }
  }
}
