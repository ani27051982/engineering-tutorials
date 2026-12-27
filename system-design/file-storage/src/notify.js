/**
 * Sync notifications: "something changed in namespace X", nothing more.
 *
 * A device could poll every namespace's journal every few seconds, but
 * almost every poll would find nothing, and the delay is half the poll
 * period on average. Instead a device holds one long-poll request with its
 * cursors ("u.ana:41, s.team:977"). The server answers as soon as one of
 * those namespaces has an entry past the cursor, or with "nothing" when the
 * timeout runs out; then the device pulls the journal (an authenticated
 * read that checks permissions) and opens a new long poll. The signal
 * carries no file data, so it can be served by a separate, cheap fleet that
 * holds millions of idle connections (Dropbox's notification servers,
 * Google Drive's push channels); Server-Sent Events or WebSockets carry the
 * same signal over one long-lived connection.
 *
 * Coalescing. In a busy shared folder every change would wake every member's
 * devices at once, and each would pull: a thundering herd of journal reads
 * on one shard. With `coalesceMs` a device is signalled at most once per
 * that interval; changes in between are picked up by the one pull that
 * follows, which trades a little delay for far fewer reads. The delayed
 * signals get random jitter: without it, devices woken together stay in
 * step and all pull at the same instant every interval (a synchronized
 * herd that overflows the shard's queue).
 *
 * Timers are injected so the same code runs on real time (the HTTP server)
 * and on the load simulation's virtual clock.
 * @module notify
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';

/** Real timers that do not keep the process alive. */
export const realTimers = Object.freeze({
  setTimeout: (fn, ms) => {
    const t = setTimeout(fn, ms);
    t.unref?.();
    return t;
  },
  clearTimeout: (t) => clearTimeout(t),
});

/** Long-poll subscriptions to namespace heads. */
export class Notifier {
  /** @type {Map<string, Set<object>>} namespace -> waiting subscriptions */
  #waiters = new Map();
  /** @type {Map<string, number>} device -> time of its last signal */
  #lastSignal = new Map();

  /**
   * @param {object} options
   * @param {(ns: string) => number} options.head current journal sequence number of a namespace
   * @param {{now(): number}} [options.clock]
   * @param {{setTimeout: Function, clearTimeout: Function}} [options.timers]
   * @param {number} [options.coalesceMs=0] minimum time between two signals to one device
   * @param {number} [options.jitter=0.5] a delayed signal waits up to this share of coalesceMs
   *   longer, at random, so devices woken together do not all pull at the same instant
   * @param {() => number} [options.rand] for the jitter
   */
  constructor({ head, clock = systemClock, timers = realTimers, coalesceMs = 0, jitter = 0.5, rand = Math.random }) {
    Object.assign(this, { head, clock, timers, coalesceMs, jitter, rand });
    this.signals = 0;
    this.timeouts = 0;
    this.coalesced = 0;
  }

  /**
   * Waits for a change past any of `cursors`.
   * @param {object} options
   * @param {Map<string, number>} options.cursors namespace -> seq the device has
   * @param {number} options.timeoutMs
   * @param {string} [options.device] for coalescing
   * @param {(result: {changed: string[], timedOut: boolean}) => void} options.onChange called once
   * @returns {object} a handle for cancel()
   */
  subscribe({ cursors, timeoutMs, device = '', onChange }) {
    const w = { cursors: new Map(cursors), device, onChange, done: false, timer: null, pending: null };
    for (const ns of w.cursors.keys()) {
      let set = this.#waiters.get(ns);
      if (!set) this.#waiters.set(ns, (set = new Set()));
      set.add(w);
    }
    w.timer = this.timers.setTimeout(() => {
      if (w.done) return;
      this.timeouts++;
      this.#finish(w, { changed: [], timedOut: true });
    }, timeoutMs);
    if (this.#changed(w).length > 0) this.#deliver(w);
    return w;
  }

  /** Namespaces with entries past the subscription's cursors. */
  #changed(w) {
    return [...w.cursors].filter(([ns, seq]) => this.head(ns) > seq).map(([ns]) => ns).sort();
  }

  #deliver(w) {
    if (w.done || w.pending) return;
    const now = this.clock.now();
    const due = (this.#lastSignal.get(w.device) ?? -Infinity) + this.coalesceMs;
    if (this.coalesceMs > 0 && w.device && due > now) {
      this.coalesced++;
      w.pending = this.timers.setTimeout(() => {
        w.pending = null;
        this.#fire(w);
      }, due - now + this.jitter * this.coalesceMs * this.rand());
      return;
    }
    this.#fire(w);
  }

  #fire(w) {
    if (w.done) return;
    const changed = this.#changed(w);
    if (changed.length === 0) return;
    this.signals++;
    if (this.coalesceMs > 0 && w.device) this.#remember(w.device);
    this.#finish(w, { changed, timedOut: false });
  }

  /** Notes a device's signal, and forgets devices whose waiting time is over. */
  #remember(device) {
    const now = this.clock.now();
    this.#lastSignal.delete(device); // set again below, so the map stays ordered by time
    this.#lastSignal.set(device, now);
    for (const [d, at] of this.#lastSignal) {
      if (at + this.coalesceMs > now) break;
      this.#lastSignal.delete(d);
    }
  }

  /** @returns {number} devices whose last signal is remembered */
  remembered() {
    return this.#lastSignal.size;
  }

  #finish(w, result) {
    w.done = true;
    if (w.timer !== null) this.timers.clearTimeout(w.timer);
    if (w.pending) this.timers.clearTimeout(w.pending);
    for (const ns of w.cursors.keys()) this.#waiters.get(ns)?.delete(w);
    w.onChange(result);
  }

  /**
   * A namespace's journal moved to `seq`: wake its subscribers.
   * @param {string} ns @param {number} seq
   */
  publish(ns, seq) {
    const set = this.#waiters.get(ns);
    if (!set) return;
    for (const w of [...set]) if (seq > w.cursors.get(ns)) this.#deliver(w);
  }

  /** Drops a subscription without calling it (the client went away). */
  cancel(w) {
    if (w.done) return;
    w.done = true;
    if (w.timer !== null) this.timers.clearTimeout(w.timer);
    if (w.pending) this.timers.clearTimeout(w.pending);
    for (const ns of w.cursors.keys()) this.#waiters.get(ns)?.delete(w);
  }

  /**
   * Promise form for the HTTP server.
   * @param {Map<string, number>} cursors @param {number} timeoutMs @param {string} [device]
   * @param {AbortSignal} [signal] cancels the wait when the client disconnects
   * @returns {Promise<{changed: string[], timedOut: boolean}>}
   */
  wait(cursors, timeoutMs, device, signal) {
    return new Promise((resolve) => {
      const w = this.subscribe({ cursors, timeoutMs, device, onChange: resolve });
      signal?.addEventListener('abort', () => {
        this.cancel(w);
        resolve({ changed: [], timedOut: true });
      }, { once: true });
    });
  }

  /** @returns {number} subscriptions waiting now */
  waiting() {
    const all = new Set();
    for (const set of this.#waiters.values()) for (const w of set) all.add(w);
    return all.size;
  }
}
