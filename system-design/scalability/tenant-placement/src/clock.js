/**
 * Time and chance, both injected. Everything that waits, measures or rolls dice gets a `timers` object and a seeded
 * source of random numbers, so the examples, the simulations and most tests run the real code on a virtual clock:
 * the same input gives the same output on every machine, and nothing sleeps.
 * @module clock
 *
 * @author Animesh Kumar Dubey
 */

/** Node's own clock. `after` returns a function that cancels the timer. */
export const realTimers = Object.freeze({
  now: () => Date.now(),
  after(ms, fn) {
    const t = setTimeout(fn, ms);
    return () => clearTimeout(t);
  },
  sleep: (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
});

/**
 * A small seeded generator (splitmix32) with the few distributions that this lesson needs.
 */
export class Random {
  /** @param {number} seed */
  constructor(seed) {
    this.state = seed >>> 0;
  }

  /** @returns {number} uniform in [0, 1) */
  next() {
    this.state = (this.state + 0x9e3779b9) >>> 0;
    let z = this.state;
    z = Math.imul(z ^ (z >>> 16), 0x21f0aaad);
    z = Math.imul(z ^ (z >>> 15), 0x735a2d97);
    return ((z ^ (z >>> 15)) >>> 0) / 4294967296;
  }

  /** @param {number} n @returns {number} an integer in 0..n-1 */
  int(n) {
    return Math.floor(this.next() * n);
  }

  /** @template T @param {T[]} list @returns {T} */
  pick(list) {
    return list[this.int(list.length)];
  }

  /** @param {number} p @returns {boolean} true with probability p */
  chance(p) {
    return this.next() < p;
  }

  /** Waiting time until the next event of a Poisson process. @param {number} mean */
  exponential(mean) {
    return -Math.log(1 - this.next()) * mean;
  }

  /** Standard normal (Box-Muller). */
  normal() {
    return Math.sqrt(-2 * Math.log(1 - this.next())) * Math.cos(2 * Math.PI * this.next());
  }
}

const earlier = (a, b) => a.t < b.t || (a.t === b.t && a.seq < b.seq);

/** Lets every waiting promise callback run before the next event. */
const drain = () => new Promise((resolve) => setImmediate(resolve));

/**
 * A clock that jumps from one event to the next. `run` is for code with promises (it lets them settle between two
 * events), `runSync` for the queue simulations, which only use callbacks and have millions of events.
 */
export class VirtualClock {
  /** @param {number} [start] */
  constructor(start = 0) {
    this.t = start;
    this.seq = 0;
    this.heap = [];
  }

  /** @returns {number} virtual milliseconds */
  now() {
    return this.t;
  }

  /** @param {number} ms @param {() => void} fn @returns {() => void} cancels the event */
  after(ms, fn) {
    const e = { t: this.t + Math.max(0, ms), seq: this.seq++, fn };
    const h = this.heap;
    let i = h.length;
    while (i > 0) {
      const parent = (i - 1) >> 1;
      if (earlier(h[parent], e)) break;
      h[i] = h[parent];
      i = parent;
    }
    h[i] = e;
    return () => {
      e.fn = null;
    };
  }

  /** @param {number} ms @returns {Promise<void>} */
  sleep(ms) {
    return new Promise((resolve) => this.after(ms, resolve));
  }

  /** Runs everything up to and including `until`, with promises. @param {number} [until] */
  async run(until = Infinity) {
    await drain();
    while (this.heap.length > 0 && this.heap[0].t <= until) {
      if (this.#fire()) await drain();
    }
    this.#rest(until);
  }

  /** The same for callbacks only. @param {number} [until] */
  runSync(until = Infinity) {
    while (this.heap.length > 0 && this.heap[0].t <= until) this.#fire();
    this.#rest(until);
  }

  /**
   * Starts an async function and runs the clock until it has finished. Loops that never end (a refresher, a sweeper)
   * may stay behind in the heap.
   * @template T @param {() => Promise<T>} fn @returns {Promise<T>}
   */
  async settle(fn) {
    let open = true;
    const p = fn().finally(() => {
      open = false;
    });
    p.catch(() => {}); // the caller sees it through the returned promise
    await drain();
    while (open && this.heap.length > 0) {
      if (this.#fire()) await drain();
    }
    if (open) throw new Error('nothing is left to do, and the function has not finished');
    return p;
  }

  #fire() {
    const h = this.heap;
    const top = h[0];
    const last = h.pop();
    const n = h.length;
    if (n > 0) {
      let i = 0;
      for (let l = 1; l < n; l = 2 * i + 1) {
        const c = l + 1 < n && earlier(h[l + 1], h[l]) ? l + 1 : l;
        if (earlier(last, h[c])) break;
        h[i] = h[c];
        i = c;
      }
      h[i] = last;
    }
    if (top.fn === null) return false; // cancelled: do not move the clock for it
    this.t = top.t;
    top.fn();
    return true;
  }

  #rest(until) {
    if (until !== Infinity) this.t = Math.max(this.t, until);
  }
}
