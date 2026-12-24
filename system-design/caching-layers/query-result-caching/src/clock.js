/**
 * Time and randomness, both injected. Everything that waits or measures
 * (database service time, feed delay, TTLs, staleness bounds) goes through
 * a `timers` object:
 *
 *   now()               milliseconds
 *   setTimeout(fn, ms)
 *   sleep(ms)           a promise
 *
 * `realTimers` is Node's event loop; `VirtualScheduler` is a discrete-event
 * clock that jumps from one event to the next. The cache code is the same in
 * both cases, so the examples, the simulation and most tests run the real
 * cache in virtual time and never sleep.
 * @module clock
 *
 * @author Animesh Kumar Dubey
 */

/** Real timers on Node's event loop; `now()` is monotonic. */
export const realTimers = Object.freeze({
  now: () => performance.now(),
  setTimeout: (fn, ms) => setTimeout(fn, ms),
  sleep: (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
});

/**
 * mulberry32: a tiny seeded PRNG, so every "random" choice is the same on
 * every run and every machine.
 * @param {number} seed
 * @returns {() => number} uniform floats in [0, 1)
 */
export function mulberry32(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

/**
 * Zipf-distributed indexes: index 0 is the most popular.
 * @param {number} n how many items
 * @param {number} s the exponent (1.0 is a typical catalogue)
 * @returns {(u: number) => number} maps a uniform [0, 1) float to 0..n-1
 */
export function zipf(n, s) {
  const cumulative = new Float64Array(n);
  let sum = 0;
  for (let i = 0; i < n; i++) {
    sum += 1 / (i + 1) ** s;
    cumulative[i] = sum;
  }
  return (u) => {
    const target = u * sum;
    let lo = 0;
    let hi = n - 1;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (cumulative[mid] > target) hi = mid;
      else lo = mid + 1;
    }
    return lo;
  };
}

/** Lets every pending promise callback run (Node drains microtasks before setImmediate). */
const drain = () => new Promise((resolve) => setImmediate(resolve));

/**
 * A virtual clock. `run()` takes events in time order (ties in the order they
 * were scheduled), moves the clock to each one, runs it, and lets the promise
 * chains it unblocked settle before the next event.
 */
export class VirtualScheduler {
  constructor() {
    this.t = 0;
    this.seq = 0;
    /** Binary min-heap of {t, seq, fn}. */
    this.heap = [];
  }

  /** @returns {number} virtual milliseconds */
  now() {
    return this.t;
  }

  /** @param {() => void} fn @param {number} ms */
  setTimeout(fn, ms) {
    const h = this.heap;
    const e = { t: this.t + Math.max(0, ms), seq: this.seq++, fn };
    let i = h.length;
    while (i > 0) {
      const p = (i - 1) >> 1;
      if (before(h[p], e)) break;
      h[i] = h[p];
      i = p;
    }
    h[i] = e;
  }

  /** @param {number} ms @returns {Promise<void>} */
  sleep(ms) {
    return new Promise((resolve) => this.setTimeout(resolve, ms));
  }

  /** Runs every event up to and including `untilMs`, then sets the clock there. */
  async run(untilMs = Infinity) {
    await drain();
    while (this.heap.length > 0 && this.heap[0].t <= untilMs) {
      const e = popMin(this.heap);
      this.t = e.t;
      e.fn();
      await drain();
    }
    if (untilMs !== Infinity) this.t = Math.max(this.t, untilMs);
  }

  /**
   * Starts an async function and runs the clock until nothing is left to do.
   * @template T
   * @param {() => Promise<T>} fn
   * @returns {Promise<T>}
   */
  async settle(fn) {
    const p = fn();
    p.catch(() => {}); // the caller sees the rejection through the returned promise
    await this.run();
    return p;
  }
}

function before(a, b) {
  return a.t < b.t || (a.t === b.t && a.seq < b.seq);
}

function popMin(h) {
  const top = h[0];
  const last = h.pop();
  const n = h.length;
  if (n === 0) return top;
  let i = 0;
  for (let l = 1; l < n; l = 2 * i + 1) {
    const c = l + 1 < n && before(h[l + 1], h[l]) ? l + 1 : l;
    if (before(last, h[c])) break;
    h[i] = h[c];
    i = c;
  }
  h[i] = last;
  return top;
}
