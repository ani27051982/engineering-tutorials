/**
 * The shared state a stateless service moves out of its processes:
 *
 * - `KVStore`: a simulated Redis. Keys are sharded by a consistent hash
 *   ring (or `mod N`, for comparison); every shard has a primary and an
 *   asynchronous replica that applies writes `replicaLagMs` later, keys
 *   have TTLs, writes return a version (the shard's log sequence number),
 *   and there is pub/sub. A shard can be taken down (`setDown`) or failed
 *   over to its replica (`failover`, which loses the writes still in the
 *   replication lag window). Every operation is one network round trip
 *   whose latency is drawn from a model (`latencyModel`), so the
 *   simulation can measure what the extra hop costs at p50 / p95 / p99.
 * - `ObjectStore`: a simulated S3-style bucket for uploads (slower hops).
 *
 * The store is in-process and synchronous; the hop latency is recorded on
 * a per-request context (`view(ctx)`), not slept, so the virtual-clock
 * simulation stays exact and the HTTP service stays fast.
 *
 * Memory stays bounded however long it runs: every write also looks at two
 * other keys of its shard and drops them if their TTL is over (Redis runs a
 * similar cycle), the replication log is trimmed as the replica applies it,
 * and the per-key counters forget the quiet keys (`MAX_TRACKED_KEYS`).
 * @module store
 *
 * Author: Animesh Kumar Dubey
 */

import { HashRing, ModuloRouter } from './hash.js';

/** Thrown when the shard that owns a key does not answer. */
export class StoreUnavailable extends Error {
  constructor(shard) {
    super(`session store shard ${shard} unavailable`);
    this.name = 'StoreUnavailable';
    this.shard = shard;
  }
}

/**
 * Round-trip latency of one store operation: a base, an exponential part
 * and a rare tail (a GC pause, a busy shard, a retransmit).
 * @param {{baseMs?: number, meanExtraMs?: number, tailP?: number, tailMinMs?: number, tailMaxMs?: number}} o
 * @param {() => number} rand
 * @returns {() => number} milliseconds
 */
export function latencyModel({ baseMs = 0.25, meanExtraMs = 0.15, tailP = 0.01, tailMinMs = 2, tailMaxMs = 12 } = {}, rand) {
  return () => {
    let ms = baseMs - meanExtraMs * Math.log(1 - rand());
    if (rand() < tailP) ms += tailMinMs + (tailMaxMs - tailMinMs) * rand();
    return ms;
  };
}

/** A new, empty per-request context for hop accounting. */
export function newCtx() {
  return { hops: 0, storeMs: 0, objectHops: 0, objectMs: 0, primaryReads: 0, replicaReads: 0, staleFallbacks: 0, batchDepth: 0 };
}

/** Per-key counters kept for hotKeys(); past this the quieter half is dropped. */
export const MAX_TRACKED_KEYS = 100_000;

const clone = (e) => ({ value: e.value, version: e.version, expiresAt: e.expiresAt });

/** The sharded, replicated key-value store. */
export class KVStore {
  /**
   * @param {object} o
   * @param {{now(): number, after(ms: number, fn: () => void): object}} o.clock
   * @param {number|string[]} [o.shards=4] a count or shard ids
   * @param {'ring'|'modulo'} [o.router='ring']
   * @param {number} [o.vnodes=128]
   * @param {number|(() => number)} [o.replicaLagMs=0] how long a write takes to reach the
   *   replica (a number, or a function drawing one per write; replication stays in order)
   * @param {(() => number)|null} [o.latency] per-hop latency (null: 0)
   * @param {number} [o.timeoutMs=50] what a call to a down shard costs before it fails
   * @param {number} [o.pubsubDelayMs=0] publish to delivery
   * @param {boolean} [o.trackKeys=true] count operations per key (hot keys)
   */
  constructor({ clock, shards = 4, router = 'ring', vnodes = 128, replicaLagMs = 0, latency = null, timeoutMs = 50, pubsubDelayMs = 0, trackKeys = true }) {
    this.clock = clock;
    const ids = Array.isArray(shards) ? shards : Array.from({ length: shards }, (_, i) => `s${i}`);
    this.routerKind = router;
    this.router = router === 'modulo' ? new ModuloRouter(ids) : new HashRing(ids, vnodes);
    this.shards = new Map(ids.map((id) => [id, KVStore.#shard(id)]));
    this.replicaLag = typeof replicaLagMs === 'function' ? replicaLagMs : () => replicaLagMs;
    this.latency = latency;
    this.timeoutMs = timeoutMs;
    this.pubsubDelayMs = pubsubDelayMs;
    this.trackKeys = trackKeys;
    this.keyOps = new Map();
    this.subs = new Map(); // channel -> Set(fn)
    this.stats = { ops: 0, failed: 0, lostOnFailover: 0, published: 0, delivered: 0 };
  }

  static #shard(id) {
    return { id, data: new Map(), replica: new Map(), log: [], applied: 0, lsn: 0, appliedLsn: 0, syncLsn: 0, visibleAt: 0, down: false, ops: 0, sweep: null };
  }

  /** @param {string} key @returns {string} shard id */
  shardOf(key) {
    return this.router.nodeFor(key);
  }

  /**
   * A view that records every round trip on `ctx` (see newCtx()).
   * @param {ReturnType<typeof newCtx>} ctx
   */
  view(ctx) {
    return new StoreView(this, ctx);
  }

  // ---- internals: one call = one round trip on ctx ---------------------
  _hop(ctx, key) {
    const s = this.shards.get(this.router.nodeFor(key));
    this.stats.ops++;
    s.ops++;
    if (this.trackKeys) this._count(key);
    if (s.down) {
      this.stats.failed++;
      if (ctx) {
        ctx.hops++;
        ctx.storeMs += this.timeoutMs;
      }
      throw new StoreUnavailable(s.id);
    }
    if (ctx && ctx.batchDepth === 0) {
      ctx.hops++;
      if (this.latency) ctx.storeMs += this.latency();
    }
    return s;
  }

  /** Counts an operation on a key. A hot key is by definition not in the quieter half. */
  _count(key) {
    this.keyOps.set(key, (this.keyOps.get(key) ?? 0) + 1);
    if (this.keyOps.size <= MAX_TRACKED_KEYS) return;
    this.keyOps = new Map([...this.keyOps].sort((a, b) => b[1] - a[1]).slice(0, MAX_TRACKED_KEYS / 2));
  }

  _live(e) {
    return e && (e.expiresAt === null || e.expiresAt > this.clock.now()) ? e : null;
  }

  /** When a write made now becomes visible on the replica (in log order). */
  _visible(s) {
    s.visibleAt = Math.max(s.visibleAt, this.clock.now() + this.replicaLag());
    return s.visibleAt;
  }

  _write(s, key, value, ttlMs) {
    const now = this.clock.now();
    const entry = { value, version: ++s.lsn, expiresAt: ttlMs ? now + ttlMs : null };
    s.data.set(key, entry);
    s.log.push({ at: this._visible(s), key, entry });
    this._housekeep(s);
    return entry;
  }

  _delete(s, key) {
    s.data.delete(key);
    s.log.push({ at: this._visible(s), key, entry: null, version: ++s.lsn });
    this._housekeep(s);
  }

  /**
   * After a write: lets the replica catch up (which trims the log) and
   * checks the next two keys for a TTL that is over. A write adds at most
   * one key, so the expired ones cannot pile up.
   */
  _housekeep(s) {
    this._catchUp(s);
    for (let i = 0; i < 2; i++) {
      s.sweep ??= s.data.entries();
      const { value, done } = s.sweep.next();
      if (done) {
        s.sweep = null;
        return;
      }
      const [key, entry] = value;
      if (!this._live(entry)) this._expire(s, key);
    }
  }

  /** Frees a key whose TTL is over, on the replica too: the sweep only walks the primary. */
  _expire(s, key) {
    s.data.delete(key);
    if (!this._live(s.replica.get(key))) s.replica.delete(key);
  }

  _catchUp(s) {
    const until = this.clock.now();
    while (s.applied < s.log.length && s.log[s.applied].at <= until) {
      const { key, entry, version } = s.log[s.applied++];
      if (entry) {
        if (this._live(entry)) s.replica.set(key, clone(entry));
        else s.replica.delete(key); // expired on the way
        s.appliedLsn = entry.version;
      } else {
        s.replica.delete(key);
        s.appliedLsn = version;
      }
    }
    if (s.applied > 4096 && s.applied * 2 > s.log.length) {
      s.log = s.log.slice(s.applied);
      s.applied = 0;
    }
  }

  // ---- operations (called through a StoreView) ----------------------------
  _get(ctx, key, { replica = false, minVersion = 0 } = {}) {
    const s = this._hop(ctx, key);
    if (replica) {
      this._catchUp(s);
      // After a resize the replica of a shard that received keys must first
      // have the whole copy (syncLsn), whatever version the client sends.
      if (s.appliedLsn >= Math.max(minVersion, s.syncLsn)) {
        if (ctx) ctx.replicaReads++;
        const e = this._live(s.replica.get(key));
        return e ? { value: e.value, version: e.version, from: 'replica', replicaLsn: s.appliedLsn } : null;
      }
      // The replica is behind what this client has already written:
      // read the primary instead (read-your-writes). Same hop in this model.
      if (ctx) ctx.staleFallbacks++;
    }
    if (ctx) ctx.primaryReads++;
    const e = this._live(s.data.get(key));
    if (!e) this._expire(s, key);
    return e ? { value: e.value, version: e.version, from: 'primary' } : null;
  }

  _set(ctx, key, value, { ttlMs = 0 } = {}) {
    return this._write(this._hop(ctx, key), key, value, ttlMs).version;
  }

  _setNX(ctx, key, value, { ttlMs = 0 } = {}) {
    const s = this._hop(ctx, key);
    if (this._live(s.data.get(key))) return false;
    this._write(s, key, value, ttlMs);
    return true;
  }

  /** Atomic read-change-write. When `fn` returns undefined the key is deleted. */
  _update(ctx, key, fn, { ttlMs = 0 } = {}) {
    const s = this._hop(ctx, key);
    const cur = this._live(s.data.get(key));
    const next = fn(cur ? cur.value : undefined);
    if (next === undefined) {
      if (cur) this._delete(s, key);
      return s.lsn;
    }
    return this._write(s, key, next, ttlMs || (cur?.expiresAt ? cur.expiresAt - this.clock.now() : 0)).version;
  }

  _incr(ctx, key, by, { ttlMs = 0 } = {}) {
    const s = this._hop(ctx, key);
    const cur = this._live(s.data.get(key));
    const value = (cur ? cur.value : 0) + by;
    this._write(s, key, value, cur?.expiresAt ? cur.expiresAt - this.clock.now() : ttlMs);
    return value;
  }

  _del(ctx, key) {
    const s = this._hop(ctx, key);
    const had = Boolean(this._live(s.data.get(key)));
    this._delete(s, key);
    return had;
  }

  _publish(ctx, channel, message) {
    this._hop(ctx, `channel:${channel}`);
    this.stats.published++;
    const fns = [...(this.subs.get(channel) ?? [])];
    const deliver = () => {
      for (const fn of fns) {
        this.stats.delivered++;
        fn(message);
      }
    };
    if (this.pubsubDelayMs > 0) this.clock.after(this.pubsubDelayMs, deliver);
    else deliver();
    return fns.length;
  }

  /**
   * @param {string} channel
   * @param {(message: any) => void} fn
   * @returns {() => void} unsubscribe
   */
  subscribe(channel, fn) {
    if (!this.subs.has(channel)) this.subs.set(channel, new Set());
    this.subs.get(channel).add(fn);
    return () => this.subs.get(channel)?.delete(fn);
  }

  // ---- operations on the store itself -------------------------------------
  /** @param {string|null} shard null: every shard @param {boolean} down */
  setDown(shard, down) {
    for (const s of this.shards.values()) if (shard === null || s.id === shard) s.down = down;
  }

  /**
   * The primary of a shard (or of every shard) dies: it stops answering,
   * and the writes the replica had not received yet are gone with it.
   * @param {string|null} shard
   * @returns {number} writes lost
   */
  crash(shard) {
    let lost = 0;
    for (const s of this.shards.values()) {
      if (shard !== null && s.id !== shard) continue;
      this._catchUp(s);
      const gone = s.log.length - s.applied;
      lost += gone;
      s.log.length = s.applied;
      s.down = true;
    }
    this.stats.lostOnFailover += lost;
    return lost;
  }

  /**
   * Promotes a shard's replica: writes not yet replicated are lost.
   * @param {string} shard
   * @returns {{lostWrites: number, lostKeys: string[]}}
   */
  failover(shard) {
    const s = this.shards.get(shard);
    this._catchUp(s);
    const lost = s.log.slice(s.applied);
    const lostKeys = [...new Set(lost.map((l) => l.key))];
    s.data = new Map([...s.replica].map(([k, e]) => [k, clone(e)]));
    s.log = [];
    s.sweep = null;
    s.applied = 0;
    s.lsn = Math.max(s.lsn, s.appliedLsn) + 1; // versions keep growing
    s.appliedLsn = s.lsn;
    s.visibleAt = 0;
    s.down = false;
    this.stats.lostOnFailover += lost.length;
    return { lostWrites: lost.length, lostKeys };
  }

  /**
   * Adds a shard: copies every key whose owner changes, and only then
   * switches the router (without the copy those sessions and carts would
   * look lost). Nothing else runs in between here; in a live store the
   * writes that arrive during the copy must go to both owners, or wait.
   *
   * A cart version is a position in the log of one shard, and a client
   * keeps sending the one it got from the old owner. So a shard that
   * receives keys continues above every position handed out so far, and its
   * replica is not read before it holds the whole copy.
   * @param {string} id
   * @param {{copy?: boolean}} [o]
   * @returns {{moved: number, total: number, movedPct: number}}
   */
  addShard(id, { copy = true } = {}) {
    const owners = new Map();
    for (const s of this.shards.values()) for (const [k, e] of s.data) if (this._live(e)) owners.set(k, [s, e]);
    const highest = Math.max(...[...this.shards.values()].map((s) => s.lsn));
    this.shards.set(id, KVStore.#shard(id));
    const nodes = [...this.router.nodes, id];
    const next = this.routerKind === 'modulo' ? new ModuloRouter(nodes) : new HashRing(nodes, this.router.vnodes);
    const moves = [...owners].map(([k, [from, e]]) => [k, from, this.shards.get(next.nodeFor(k)), e]).filter(([, from, to]) => from !== to);
    if (copy) {
      for (const [k, , to, e] of moves) {
        to.lsn = Math.max(to.lsn, highest);
        this._write(to, k, e.value, e.expiresAt === null ? 0 : Math.max(1, e.expiresAt - this.clock.now()));
        to.syncLsn = to.lsn;
      }
    }
    this.router = next;
    for (const [k, from] of moves) this._delete(from, k);
    return { moved: moves.length, total: owners.size, movedPct: owners.size ? Math.round((1000 * moves.length) / owners.size) / 10 : 0 };
  }

  /** Live keys per shard. */
  keysPerShard() {
    const out = {};
    for (const s of this.shards.values()) {
      let n = 0;
      for (const e of s.data.values()) if (this._live(e)) n++;
      out[s.id] = n;
    }
    return out;
  }

  /** Operations per shard so far. */
  opsPerShard() {
    return Object.fromEntries([...this.shards.values()].map((s) => [s.id, s.ops]));
  }

  /**
   * The busiest keys (hot keys), by operation count.
   * @param {number} [k=5]
   * @returns {{key: string, ops: number, sharePct: number, shard: string}[]}
   */
  hotKeys(k = 5) {
    const total = this.stats.ops || 1;
    return [...this.keyOps].sort((a, b) => b[1] - a[1] || (a[0] < b[0] ? -1 : 1)).slice(0, k)
      .map(([key, ops]) => ({ key, ops, sharePct: Math.round((1000 * ops) / total) / 10, shard: this.router.nodeFor(key) }));
  }
}

/** The per-request face of the store: same calls, hops recorded on ctx. */
export class StoreView {
  constructor(store, ctx) {
    this.store = store;
    this.ctx = ctx;
  }

  get(key, o) {
    return this.store._get(this.ctx, key, o);
  }

  set(key, value, o) {
    return this.store._set(this.ctx, key, value, o);
  }

  setNX(key, value, o) {
    return this.store._setNX(this.ctx, key, value, o);
  }

  update(key, fn, o) {
    return this.store._update(this.ctx, key, fn, o);
  }

  incr(key, by = 1, o) {
    return this.store._incr(this.ctx, key, by, o);
  }

  del(key) {
    return this.store._del(this.ctx, key);
  }

  publish(channel, message) {
    return this.store._publish(this.ctx, channel, message);
  }

  /**
   * Runs several commands as one round trip (a pipeline or a Lua script).
   * The shop does not use it yet: it shows how the session read and the
   * cart read could share one hop.
   * @template T @param {() => T} fn @returns {T}
   */
  batch(fn) {
    const ctx = this.ctx;
    ctx.batchDepth = (ctx.batchDepth ?? 0) + 1;
    const before = ctx.hops;
    try {
      return fn();
    } finally {
      ctx.batchDepth--;
      if (ctx.batchDepth === 0 && ctx.hops === before) {
        ctx.hops++;
        if (this.store.latency) ctx.storeMs += this.store.latency();
      }
    }
  }
}

/** A simulated object store (S3-style): every instance sees every object. */
export class ObjectStore {
  /** @param {{latency?: (() => number)|null}} [o] */
  constructor({ latency = null } = {}) {
    this.latency = latency;
    this.objects = new Map();
    this.stats = { puts: 0, gets: 0 };
  }

  _hop(ctx) {
    if (!ctx) return;
    ctx.objectHops++;
    if (this.latency) ctx.objectMs += this.latency();
  }

  put(ctx, key, value) {
    this._hop(ctx);
    this.stats.puts++;
    this.objects.set(key, value);
  }

  get(ctx, key) {
    this._hop(ctx);
    this.stats.gets++;
    return this.objects.get(key) ?? null;
  }
}
