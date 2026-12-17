/**
 * Time. Everything in this lesson that waits or measures (backend
 * timeouts, the facade's added latency, CDC polling and lag, backfill
 * throttling, burn-rate windows, the rollout schedule) goes through a
 * `timers` object:
 *
 *   now()                 milliseconds (monotonic for the real timers)
 *   setTimeout(fn, ms)    returns a handle
 *   clearTimeout(handle)
 *   defer(fn)             run fn after the current tick
 *   sleep(ms)             a promise that resolves after ms
 *
 * `realTimers` uses Node's timers; `VirtualScheduler` is a discrete-event
 * clock that only moves when it runs the next event. The facade, the
 * services and the migration pipeline are the same async code in both
 * cases, so the simulation and the tests drive the real code on a virtual
 * clock and never sleep.
 * @module clock
 *
 * @author Animesh Kumar Dubey
 */

/** The wall clock, for log timestamps. */
export const systemClock = Object.freeze({
  /** @returns {number} milliseconds since the Unix epoch */
  now: () => Date.now(),
});

/** Real timers on Node's event loop; `now()` is monotonic. */
export const realTimers = Object.freeze({
  now: () => performance.now(),
  setTimeout: (fn, ms) => setTimeout(fn, ms),
  clearTimeout: (handle) => clearTimeout(handle),
  defer: (fn) => setImmediate(fn),
  sleep: (ms) => new Promise((resolve) => setTimeout(resolve, ms)),
});

/**
 * mulberry32: a tiny seeded PRNG, so every "random" choice (workload,
 * latencies, jitter) is identical on every run.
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

/** A min-heap of timed events; ties run in scheduling order. */
class EventHeap {
  constructor() {
    this.heap = [];
    this.n = 0;
  }

  static less(a, b) {
    return a.t < b.t || (a.t === b.t && a.n < b.n);
  }

  push(t, fn) {
    const h = this.heap;
    const e = { t, n: this.n++, fn, cancelled: false };
    h.push(e);
    let i = h.length - 1;
    while (i > 0) {
      const p = (i - 1) >> 1;
      if (EventHeap.less(h[p], e)) break;
      h[i] = h[p];
      i = p;
    }
    h[i] = e;
    return e;
  }

  pop() {
    const h = this.heap;
    if (h.length === 0) return undefined;
    const top = h[0];
    const last = h.pop();
    if (h.length > 0) {
      let i = 0;
      for (;;) {
        const l = 2 * i + 1;
        if (l >= h.length) break;
        const r = l + 1;
        const c = r < h.length && EventHeap.less(h[r], h[l]) ? r : l;
        if (EventHeap.less(last, h[c])) break;
        h[i] = h[c];
        i = c;
      }
      h[i] = last;
    }
    return top;
  }

  peek() {
    return this.heap[0];
  }

  get size() {
    return this.heap.length;
  }
}

/** Lets every pending promise callback run (Node drains microtasks before setImmediate). */
const drain = () => new Promise((resolve) => setImmediate(resolve));

/**
 * A virtual clock with timers. `run()` pops events in time order, sets the
 * clock to each event's time, runs it, then lets every promise chain that
 * it unblocked settle before the next event. So `await timers.sleep(50)`
 * inside the real facade or CDC code takes 50 virtual ms and no real time.
 */
export class VirtualScheduler {
  /** @param {number} [startMs=0] */
  constructor(startMs = 0) {
    this.t = startMs;
    this.events = new EventHeap();
    this.ran = 0;
  }

  /** @returns {number} */
  now() {
    return this.t;
  }

  /** @param {() => void} fn @param {number} ms @returns {object} handle */
  setTimeout(fn, ms) {
    return this.events.push(this.t + Math.max(0, ms || 0), fn);
  }

  /** @param {object} handle */
  clearTimeout(handle) {
    if (handle) handle.cancelled = true;
  }

  /** @param {() => void} fn */
  defer(fn) {
    return this.setTimeout(fn, 0);
  }

  /** @param {number} ms @returns {Promise<void>} */
  sleep(ms) {
    return new Promise((resolve) => this.setTimeout(resolve, ms));
  }

  /**
   * Runs events until none is left (or the next one is after `untilMs`).
   * @param {number} [untilMs=Infinity]
   */
  async run(untilMs = Infinity) {
    await drain();
    for (;;) {
      const next = this.events.peek();
      if (!next || next.t > untilMs) break;
      this.events.pop();
      if (next.cancelled) continue;
      this.t = next.t;
      this.ran++;
      next.fn();
      await drain();
    }
    if (untilMs !== Infinity && untilMs > this.t) this.t = untilMs;
  }

  /**
   * Starts an async function and runs the clock until it settles.
   * @template T
   * @param {() => Promise<T>} fn
   * @returns {Promise<T>}
   */
  async settle(fn) {
    const p = fn();
    p.catch(() => {});
    await this.run();
    return p;
  }
}
