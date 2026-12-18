/**
 * Time and randomness. Everything that waits or measures (a cold start's
 * init phase, a handler's duration, a timeout, an idle instance's reaper,
 * a queue's visibility timeout, retry backoff, the workload's arrivals)
 * goes through a `clock` object:
 *
 *   now()            milliseconds
 *   after(ms, fn)    run fn later, returns a handle
 *   cancel(handle)
 *
 * `realClock` uses Node's timers (the HTTP service). `SimClock` is a
 * synchronous discrete-event clock: `run()` pops the next event, moves the
 * clock to its time and calls it. The platform, the queues, the pollers,
 * the orchestrator and the handlers are the same code in both cases, so
 * the load test drives the real runtime on a virtual clock and never
 * sleeps. The runtime is written with callbacks, not promises, so one
 * virtual event costs a heap pop and a function call.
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
export const realClock = Object.freeze({
  now: () => performance.now(),
  after: (ms, fn) => (ms > 0 ? { t: setTimeout(fn, ms) } : { i: setImmediate(fn) }),
  cancel: (h) => {
    if (!h) return;
    if (h.t) clearTimeout(h.t);
    else clearImmediate(h.i);
  },
});

/**
 * mulberry32: a tiny seeded PRNG, so every "random" choice (arrivals,
 * durations, keys, failures, jitter) is identical on every run.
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
 * An exponentially distributed sample with the given mean.
 * @param {() => number} rand @param {number} mean
 */
export function expSample(rand, mean) {
  return -mean * Math.log(1 - rand());
}

/**
 * FNV-1a with a murmur finaliser: a stable 32-bit hash of a string key
 * (the same key lands on the same partition on every run and machine).
 * @param {string} key
 * @returns {number}
 */
export function hashKey(key) {
  let h = 0x811c9dc5;
  for (let i = 0; i < key.length; i++) {
    h ^= key.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
  h ^= h >>> 16;
  h = Math.imul(h, 0x85ebca6b);
  h ^= h >>> 13;
  h = Math.imul(h, 0xc2b2ae35);
  h ^= h >>> 16;
  return h >>> 0;
}

/**
 * Zipf sampler over 1..n: P(k) proportional to 1 / k^s.
 * @returns {(u: number) => number}
 */
export function zipf(n, s) {
  const cdf = new Float64Array(n);
  let sum = 0;
  for (let k = 1; k <= n; k++) {
    sum += 1 / k ** s;
    cdf[k - 1] = sum;
  }
  for (let i = 0; i < n; i++) cdf[i] /= sum;
  return (u) => {
    let lo = 0;
    let hi = n - 1;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (cdf[mid] < u) lo = mid + 1;
      else hi = mid;
    }
    return lo + 1;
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

/** A synchronous virtual clock. */
export class SimClock {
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

  /** @param {number} ms @param {() => void} fn @returns {object} handle */
  after(ms, fn) {
    return this.events.push(this.t + Math.max(0, ms || 0), fn);
  }

  /** @param {object} handle */
  cancel(handle) {
    if (handle) handle.cancelled = true;
  }

  /** @returns {number} events still scheduled (cancelled ones included) */
  get pending() {
    return this.events.size;
  }

  /**
   * Runs events in time order until none is left, or the next one is after
   * `untilMs` (the clock then stands at `untilMs`).
   * @param {number} [untilMs=Infinity]
   */
  run(untilMs = Infinity) {
    for (;;) {
      const next = this.events.peek();
      if (!next || next.t > untilMs) break;
      this.events.pop();
      if (next.cancelled) continue;
      this.t = next.t;
      this.ran++;
      next.fn();
    }
    if (untilMs !== Infinity && untilMs > this.t) this.t = untilMs;
  }
}
