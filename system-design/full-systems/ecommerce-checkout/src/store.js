/**
 * A partitioned key-value store (think DynamoDB, Cassandra or a Redis
 * cluster), simulated in memory with real costs:
 *
 * - keys are routed to partitions on a consistent-hash ring (or hash mod
 *   N, for the comparison);
 * - every operation pays a network hop each way (`netMs`) and holds its
 *   partition for `serviceMs`; operations on one partition run one at a
 *   time, in arrival order, so a hot key queues exactly like a hot shard;
 * - a partition whose queue is longer than `maxQueueMs` rejects at once
 *   with BUSY (load shedding at the shard);
 * - `update(key, fn)` is an atomic read-modify-write on one key (what a
 *   conditional write, a Lua script or a single-partition transaction
 *   gives you). `fn` may also return events to append to the partition's
 *   **outbox** in the same atomic step: that is the transactional outbox;
 * - every record has a version, so `cas` (compare-and-set) is easy.
 *
 * Callbacks, not promises: `cb(err, result)` is called on the store's
 * clock, so the same code runs on the virtual clock of the simulation and
 * on real timers in the HTTP service.
 * @module store
 *
 * Author: Animesh Kumar Dubey
 */

import { HashRing, moduloRoute } from './hash.js';

/**
 * Deep copy of plain JSON-like data (objects, arrays, primitives), which is
 * all the store holds. Cheaper than structuredClone for small records.
 */
export function copy(v) {
  if (v === null || typeof v !== 'object') return v;
  if (Array.isArray(v)) {
    const out = new Array(v.length);
    for (let i = 0; i < v.length; i++) out[i] = copy(v[i]);
    return out;
  }
  const out = {};
  for (const k in v) out[k] = copy(v[k]);
  return out;
}

/** Errors with a stable `code`. */
export class StoreError extends Error {
  /** @param {string} code @param {string} [message] */
  constructor(code, message) {
    super(message ?? code);
    this.code = code;
  }
}

export class PartitionedStore {
  /**
   * @param {object} o
   * @param {{now(): number, after(ms: number, fn: Function): any}} o.clock
   * @param {string} [o.name] prefix of the partition ids
   * @param {number} [o.partitions]
   * @param {number} [o.vnodes] ring points per partition
   * @param {'ring'|'modulo'} [o.router]
   * @param {number} [o.netMs] one-way network time
   * @param {number} [o.serviceMs] time an operation holds its partition
   * @param {number} [o.maxQueueMs] queue length (in ms of waiting) past which the partition sheds
   */
  constructor({ clock, name = 'kv', partitions = 8, vnodes = 64, router = 'ring', netMs = 0, serviceMs = 0, maxQueueMs = Infinity }) {
    Object.assign(this, { clock, name, router, netMs, serviceMs, maxQueueMs });
    this.ring = new HashRing(vnodes);
    this.parts = [];
    this.byId = new Map();
    this.ops = 0;
    this.rejected = 0;
    this.outboxListeners = [];
    for (let i = 0; i < partitions; i++) this.#addPartition();
  }

  #addPartition() {
    const id = `${this.name}-${this.parts.length}`;
    const p = { id, index: this.parts.length, data: new Map(), outbox: [], busyUntil: 0, ops: 0, rejected: 0, maxWaitMs: 0 };
    this.parts.push(p);
    this.byId.set(id, p);
    this.ring.add(id);
    return p;
  }

  /** @param {string} key @returns {object} the partition that owns `key` */
  partitionOf(key) {
    return this.router === 'ring' ? this.byId.get(this.ring.route(key)) : this.parts[moduloRoute(key, this.parts.length)];
  }

  /** Calls `fn(partition)` whenever an update appends to an outbox. */
  onOutbox(fn) {
    this.outboxListeners.push(fn);
  }

  /**
   * Schedules one operation on the partition that owns `key`.
   * @param {string} key
   * @param {(rec: {value: any, version: number}|null, now: number) => object|undefined} fn
   * @param {(err: Error|null, result?: any) => void} cb
   */
  #op(key, fn, cb) {
    const c = this.clock;
    const now = c.now();
    const p = this.partitionOf(key);
    const arrive = now + this.netMs;
    const start = Math.max(arrive, p.busyUntil);
    const wait = start - arrive;
    if (wait > this.maxQueueMs) {
      p.rejected++;
      this.rejected++;
      c.after(2 * this.netMs, () => cb(new StoreError('BUSY', `partition ${p.id} is overloaded`)));
      return;
    }
    if (wait > p.maxWaitMs) p.maxWaitMs = wait;
    p.busyUntil = start + this.serviceMs;
    p.ops++;
    this.ops++;
    // One event per operation: it is applied and answered netMs after it
    // finishes on the partition. Every operation on a partition is shifted
    // by the same netMs, so their order (and so every result) is the same
    // as applying at start + serviceMs; it halves the simulation's events.
    c.after(start + this.serviceMs + this.netMs - now, () => {
      let out;
      let err = null;
      try {
        out = this.#apply(this.partitionOf(key), key, fn);
      } catch (e) {
        err = e;
      }
      cb(err, out);
    });
  }

  /** Runs `fn` on the current record of `key` and stores what it returns. */
  #apply(p, key, fn) {
    const rec = p.data.get(key) ?? null;
    const r = fn(rec ? { value: rec.value, version: rec.version } : null, this.clock.now()) ?? {};
    if ('set' in r) p.data.set(key, { value: r.set, version: (rec?.version ?? 0) + 1 });
    else if (r.del) p.data.delete(key);
    if (r.emit && r.emit.length) {
      for (const e of r.emit) p.outbox.push(e);
      for (const l of this.outboxListeners) l(p);
    }
    return r.result;
  }

  /**
   * Atomic read-modify-write. `fn(rec, now)` gets the live record (or
   * null) and returns `{set}` to write a new value, `{del: true}` to
   * delete, `{emit: [...]}` to append events to the outbox in the same
   * step, and `{result}` for the caller. `fn` must not keep references
   * to `rec.value` after it returns.
   */
  update(key, fn, cb) {
    this.#op(key, fn, cb);
  }

  /** Read: `cb(null, {value, version}|null)`; the value is a copy. */
  get(key, cb) {
    this.#op(key, (rec) => ({ result: rec ? { value: copy(rec.value), version: rec.version } : null }), cb);
  }

  /** Blind write (last writer wins). */
  put(key, value, cb) {
    this.#op(key, () => ({ set: value, result: true }), cb);
  }

  /** Write only if the version is still `version` (0: only if absent). */
  cas(key, version, value, cb) {
    this.#op(key, (rec) => ((rec?.version ?? 0) === version ? { set: value, result: true } : { result: false }), cb);
  }

  /** Delete. */
  del(key, cb) {
    this.#op(key, () => ({ del: true, result: true }), cb);
  }

  // -- synchronous helpers (setup, tests, sweeps, scrapes) ------------------

  /** A copy of the value of `key`, without paying for an operation. */
  peek(key) {
    const rec = this.partitionOf(key).data.get(key);
    return rec ? copy(rec.value) : undefined;
  }

  /** The live record (sweepers and audits only). */
  raw(key) {
    return this.partitionOf(key).data.get(key);
  }

  /** Writes a value directly (setup). */
  seed(key, value) {
    const p = this.partitionOf(key);
    const rec = p.data.get(key);
    p.data.set(key, { value, version: (rec?.version ?? 0) + 1 });
  }

  /** @returns {Iterable<[string, {value: any, version: number}]>} every record */
  *entries() {
    for (const p of this.parts) yield* p.data;
  }

  /** @returns {number} keys stored */
  get size() {
    let n = 0;
    for (const p of this.parts) n += p.data.size;
    return n;
  }

  /** @returns {number} events written to outboxes and not yet published */
  get outboxPending() {
    let n = 0;
    for (const p of this.parts) n += p.outbox.length;
    return n;
  }

  /**
   * Rebalancing: adds `count` partitions and moves every key whose owner
   * changed. With `copy` the record is copied to its new partition before
   * the router switches (no key is lost); without it, the moved keys are
   * simply not found any more (what a resize without migration does).
   * @param {number} count
   * @param {{copy?: boolean}} [o]
   * @returns {{moved: number, total: number, lost: number, movedPct: number}}
   */
  addPartitions(count, { copy = true } = {}) {
    const owner = new Map();
    for (const p of this.parts) for (const k of p.data.keys()) owner.set(k, p);
    for (let i = 0; i < count; i++) this.#addPartition();
    let moved = 0;
    let lost = 0;
    for (const [k, from] of owner) {
      const to = this.partitionOf(k);
      if (to === from) continue;
      moved++;
      const rec = from.data.get(k);
      from.data.delete(k);
      if (copy) to.data.set(k, rec);
      else lost++;
    }
    const total = owner.size;
    return { moved, total, lost, movedPct: total ? Math.round((10_000 * moved) / total) / 100 : 0 };
  }

  /** Per-partition operation counts and key counts. */
  partitionStats() {
    return this.parts.map((p) => ({ id: p.id, ops: p.ops, keys: p.data.size, rejected: p.rejected, maxWaitMs: Math.round(p.maxWaitMs * 100) / 100 }));
  }
}

/**
 * Small helper for tests and scripts on a SimClock: runs an operation that
 * takes a callback, runs the clock event by event until it answered (so
 * periodic timers do not keep it running), returns the answer.
 * @param {import('./clock.js').SimClock} clock
 * @param {(cb: Function) => void} start
 * @returns {any} the result (throws the error)
 */
export function settle(clock, start) {
  let done = false;
  let err = null;
  let out;
  start((e, r) => {
    done = true;
    err = e;
    out = r;
  });
  while (!done) {
    const next = clock.events.peek();
    if (!next) break;
    clock.run(next.t);
  }
  if (!done) throw new Error('operation never answered');
  if (err) throw err;
  return out;
}

/**
 * Repeats an idempotent operation every `waitMs` until it succeeds. For
 * work that must not be dropped when a partition answers BUSY: giving
 * stock back, writing the saga log after a step that already happened.
 * @param {{after(ms: number, fn: Function): any}} clock
 * @param {(cb: Function) => void} op
 * @param {(err: null, result: any) => void} cb
 */
export function untilDone(clock, op, cb, waitMs = 200) {
  op((err, r) => (err ? clock.after(waitMs, () => untilDone(clock, op, cb, waitMs)) : cb(null, r)));
}

/**
 * Runs `fns` (each `(cb) => void`) in parallel; `cb(firstErr, results)`
 * once all answered.
 */
export function parallel(fns, cb) {
  if (fns.length === 0) {
    cb(null, []);
    return;
  }
  const out = new Array(fns.length);
  let left = fns.length;
  let first = null;
  fns.forEach((fn, i) =>
    fn((err, r) => {
      if (err && !first) first = err;
      out[i] = err ? { err } : r;
      if (--left === 0) cb(first, out);
    }),
  );
}
