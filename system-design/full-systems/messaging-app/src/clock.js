/**
 * Time and randomness. Everything that waits or measures (a long poll, a
 * gateway heartbeat, a reconnect backoff, a disappearing-message timer, an
 * inbox TTL, the workload's arrivals) goes through a `clock` object:
 *
 *   now()            milliseconds
 *   after(ms, fn)    run fn later, returns a handle
 *   cancel(handle)
 *
 * `realClock` uses Node's timers (the HTTP service). `SimClock` is a
 * synchronous discrete-event clock: `run()` pops the next event, moves the
 * clock to its time and calls it. The server parts (directory, sequencer,
 * inboxes, connection registry, gateways, push) and the device-side
 * delivery buffer are the same code in both cases, so the simulation drives
 * the real code on a virtual clock and never sleeps.
 *
 * Randomness: `mulberry32` gives seeded floats (arrivals, skew, jitter) and
 * `seededBytes` gives seeded bytes, so even key pairs are identical on every
 * run of a scenario. The HTTP service uses `crypto.randomBytes`.
 * @module clock
 *
 * Author: Animesh Kumar Dubey
 */

import { createHash, randomBytes as cryptoRandomBytes } from 'node:crypto';
/** The wall clock, for log timestamps. */
export const systemClock = Object.freeze({
  /** @returns {number} milliseconds since the Unix epoch */
  now: () => Date.now(),
});

/**
 * Real timers on Node's event loop; `now()` is wall-clock milliseconds since
 * the Unix epoch. Timers are unref'd: the HTTP server keeps the process
 * alive, and a pending lease or idle timer never holds up a shutdown.
 */
export const realClock = Object.freeze({
  now: () => Date.now(),
  after: (ms, fn) => (ms > 0 ? { t: setTimeout(fn, ms).unref() } : { i: setImmediate(fn) }),
  cancel: (h) => {
    if (!h) return;
    if (h.t) clearTimeout(h.t);
    else clearImmediate(h.i);
  },
});

/**
 * mulberry32: a tiny seeded PRNG, so every "random" choice (arrivals,
 * keys, failures, jitter) is identical on every run.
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

/**
 * Seeded bytes for deterministic key generation in scenarios and tests
 * (SHA-256 in counter mode over the seed). Never use this for real keys:
 * the point of a real key is that nobody can recompute it.
 * @param {string|number} seed
 * @returns {(n: number) => Buffer}
 */
export function seededBytes(seed) {
  let counter = 0;
  let pool = Buffer.alloc(0);
  return (n) => {
    while (pool.length < n) {
      pool = Buffer.concat([pool, createHash('sha256').update(`${seed}/${counter++}`).digest()]);
    }
    const out = pool.subarray(0, n);
    pool = pool.subarray(n);
    return Buffer.from(out);
  };
}

/** Real randomness, for the HTTP service and real clients. */
export const secureBytes = (n) => cryptoRandomBytes(n);
