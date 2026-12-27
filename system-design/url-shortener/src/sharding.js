/**
 * Sharded, replicated storage for short links.
 *
 * - Partitioning: the short code is the partition key. A consistent-hash
 *   ring with virtual nodes maps each code to a shard, so adding a shard
 *   moves about 1/(N+1) of the keys instead of nearly all of them (as
 *   `hash % N` would).
 * - Replication: each shard is a primary plus followers. Writes go to the
 *   primary; followers apply them later (asynchronous replication), so a
 *   follower can be behind.
 * - Consistency for reads ("replica-fallback", the default): read a
 *   follower, and if it says "not found", ask the primary before answering
 *   404. A link's target never changes after creation, so a follower that
 *   has the link gives the right target; its "not found" can be stale (the
 *   link was just created). This gives read-your-writes for new links while
 *   most reads still go to followers. The "replica" policy shows the
 *   anomaly this avoids. A delete can be stale too: until a follower applies
 *   the tombstone it still answers with the live link (the read cache keeps
 *   the tombstone on the instance that deleted, see readcache.js).
 * - Hot links: a key read `threshold` times or more in a window is copied to
 *   `fanout` more shards and its reads are spread round-robin over every
 *   node holding it, so one viral link cannot saturate one node. Only reads
 *   that reach this store count, not the clicks a cache in front answers.
 * - No failover: a code is always read from the same follower. If that node
 *   is down, the read fails (503) although the other nodes have the row.
 * @module sharding
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';
import { DuplicateKeyError } from './store.js';

/**
 * 32-bit FNV-1a: fast, deterministic, good enough spread for a hash ring.
 * @param {string} s
 * @returns {number} unsigned 32-bit hash
 */
export function fnv1a32(s) {
  let h = 0x811c9dc5;
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
  // Final avalanche (murmur3 fmix32) so similar keys spread over the ring.
  h ^= h >>> 16;
  h = Math.imul(h, 0x85ebca6b);
  h ^= h >>> 13;
  h = Math.imul(h, 0xc2b2ae35);
  h ^= h >>> 16;
  return h >>> 0;
}

/** Consistent-hash ring with virtual nodes. */
export class HashRing {
  /** @param {{nodes?: string[], vnodes?: number}} [options] */
  constructor({ nodes = [], vnodes = 64 } = {}) {
    this.vnodes = vnodes;
    this.points = []; // sorted [{hash, node}]
    this.nodes = new Set();
    for (const n of nodes) this.add(n);
  }

  /** @param {string} node */
  add(node) {
    if (this.nodes.has(node)) return;
    this.nodes.add(node);
    for (let v = 0; v < this.vnodes; v++) this.points.push({ hash: fnv1a32(`${node}#${v}`), node });
    // Ties broken by name, so the ring is identical on every server.
    this.points.sort((a, b) => a.hash - b.hash || (a.node < b.node ? -1 : 1));
  }

  /** @param {string} node */
  remove(node) {
    this.nodes.delete(node);
    this.points = this.points.filter((p) => p.node !== node);
  }

  #index(key) {
    const h = fnv1a32(key);
    let lo = 0;
    let hi = this.points.length;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (this.points[mid].hash < h) lo = mid + 1;
      else hi = mid;
    }
    return lo % this.points.length;
  }

  /** @param {string} key @returns {string} the node that owns the key */
  owner(key) {
    if (this.points.length === 0) throw new Error('empty ring');
    return this.points[this.#index(key)].node;
  }

  /**
   * The first n distinct nodes clockwise from the key (owner first).
   * @param {string} key @param {number} n @returns {string[]}
   */
  owners(key, n) {
    const out = [];
    for (let i = this.#index(key), seen = 0; out.length < Math.min(n, this.nodes.size) && seen < this.points.length; i = (i + 1) % this.points.length, seen++) {
      const node = this.points[i].node;
      if (!out.includes(node)) out.push(node);
    }
    return out;
  }
}

/**
 * How many of `keys` change owner when going from n to n+1 buckets with
 * plain modulo hashing (for comparison with the ring).
 * @param {string[]} keys @param {number} n @returns {number}
 */
export function movedWithModulo(keys, n) {
  return keys.filter((k) => fnv1a32(k) % n !== fnv1a32(k) % (n + 1)).length;
}

/** Counts reads per key per time window and reports keys at or over a threshold. */
export class HotKeyDetector {
  /** @param {{threshold?: number, windowMs?: number, clock?: {now(): number}, onCool?: (key: string) => void}} [options] onCool: called once when a key is no longer hot */
  constructor({ threshold = 1000, windowMs = 1000, clock = systemClock, onCool = () => {} } = {}) {
    Object.assign(this, { threshold, windowMs, clock, onCool });
    this.window = -1;
    this.counts = new Map();
    this.hotUntil = new Map();
  }

  /** @param {string} key @returns {boolean} true while the key is hot */
  observe(key) {
    const now = this.clock.now();
    const w = Math.floor(now / this.windowMs);
    if (w !== this.window) {
      this.window = w;
      // Memory is bounded by one window of distinct keys, so keys that were
      // hot go too, even if nobody ever reads them again.
      this.counts.clear();
      for (const [k, until] of this.hotUntil) {
        if (until > now) continue;
        this.hotUntil.delete(k);
        this.onCool(k);
      }
    }
    const c = (this.counts.get(key) ?? 0) + 1;
    this.counts.set(key, c);
    // Stays hot for one more window after it was last over the threshold,
    // so a key does not flap at the window boundary.
    if (c >= this.threshold) this.hotUntil.set(key, (w + 2) * this.windowMs);
    return this.hotUntil.has(key);
  }
}

/** One shard: a primary and its followers, with an async replication log. */
export class ReplicaSet {
  /** @param {string} name @param {number} followers */
  constructor(name, followers) {
    this.name = name;
    this.primary = new Map();
    this.followers = Array.from({ length: followers }, () => new Map());
    this.pending = []; // ops written on the primary, not yet on the followers
    this.hotCopies = new Map(); // copies of hot links owned by other shards
  }

  /** Node ids, primary first ("s0/p", "s0/r1", ...). */
  nodeIds() {
    return [`${this.name}/p`, ...this.followers.map((_, i) => `${this.name}/r${i + 1}`)];
  }

  /** Applies every pending op to every follower. @returns {number} ops applied */
  replicate() {
    const n = this.pending.length;
    for (const [code, row] of this.pending) for (const f of this.followers) f.set(code, row);
    this.pending = [];
    return n;
  }
}

/** The sharded, replicated store. Same async interface as SlowStore. */
export class ShardedStore {
  /**
   * @param {object} [options]
   * @param {number|string[]} [options.shards=8] count or names
   * @param {number} [options.followers=2] followers per shard
   * @param {number} [options.vnodes=64]
   * @param {'primary'|'replica'|'replica-fallback'} [options.readPolicy='replica-fallback']
   * @param {'sync'|'async'|'manual'} [options.replication='manual'] when followers catch up:
   *   on every write, on the next event-loop turn, or only when replicate() is called
   * @param {null|{threshold: number, windowMs: number, fanout: number}} [options.hot] hot-link replication
   * @param {(nodeId: string, op: string) => void} [options.hook] called before every node access;
   *   may throw to simulate a slow or failed node (the load-test model uses it)
   * @param {{now(): number}} [options.clock]
   */
  constructor({ shards = 8, followers = 2, vnodes = 64, readPolicy = 'replica-fallback', replication = 'manual', hot = null, hook = null, clock = systemClock } = {}) {
    const names = Array.isArray(shards) ? shards : Array.from({ length: shards }, (_, i) => `s${i}`);
    this.followerCount = followers;
    this.sets = new Map(names.map((n) => [n, new ReplicaSet(n, followers)]));
    this.ring = new HashRing({ nodes: names, vnodes });
    Object.assign(this, { readPolicy, replication, hook, clock });
    this.hot = hot ? { ...hot, detector: new HotKeyDetector({ threshold: hot.threshold, windowMs: hot.windowMs, clock, onCool: (code) => this.#dropHot(code) }), rr: 0 } : null;
    this.reads = 0; // logical reads, like SlowStore.reads
    this.writes = 0;
    this.nodeReads = new Map();
    this.primaryFallbacks = 0;
  }

  /** @param {string} code @returns {ReplicaSet} */
  shardFor(code) {
    return this.sets.get(this.ring.owner(code));
  }

  #touch(nodeId, op) {
    if (op === 'read') this.nodeReads.set(nodeId, (this.nodeReads.get(nodeId) ?? 0) + 1);
    if (this.hook) this.hook(nodeId, op);
  }

  #afterWrite(set) {
    if (this.replication === 'sync') set.replicate();
    else if (this.replication === 'async' && set.pending.length === 1) setImmediate(() => set.replicate());
  }

  #copy(row) {
    return row ? { ...row } : null;
  }

  /**
   * @param {string} code
   * @returns {Promise<object|null>} the record (a tombstone has deleted: true), or null
   */
  async get(code) {
    this.reads++;
    const set = this.shardFor(code);
    if (this.hot && this.hot.detector.observe(code)) {
      const holders = this.#hotHolders(code, set);
      if (holders) {
        // Spread a hot link over every node that holds a copy.
        const [nodeId, map] = holders[this.hot.rr++ % holders.length];
        this.#touch(nodeId, 'read');
        return this.#copy(map.get(code));
      }
    }
    const ids = set.nodeIds();
    if (this.readPolicy === 'primary' || set.followers.length === 0) {
      this.#touch(ids[0], 'read');
      return this.#copy(set.primary.get(code));
    }
    // A stable follower per code keeps each follower's page cache warm.
    const f = fnv1a32(`${code}/follower`) % set.followers.length;
    this.#touch(ids[f + 1], 'read');
    const row = set.followers[f].get(code);
    if (row || this.readPolicy === 'replica') return this.#copy(row);
    // Not on the follower: maybe it is just behind. Only the primary may say 404.
    this.primaryFallbacks++;
    this.#touch(ids[0], 'read');
    return this.#copy(set.primary.get(code));
  }

  #hotHolders(code, set) {
    if (!set.primary.has(code)) return null;
    const row = set.primary.get(code);
    if (row.deleted) return null;
    const extra = this.ring.owners(code, 1 + this.hot.fanout).slice(1).map((n) => this.sets.get(n));
    for (const s of extra) if (!s.hotCopies.has(code)) s.hotCopies.set(code, { ...row });
    const holders = set.nodeIds().map((id, i) => [id, i === 0 ? set.primary : set.followers[i - 1]]);
    // Only followers that already have the row may serve it.
    const usable = holders.filter(([, m]) => m.has(code));
    for (const s of extra) for (const id of s.nodeIds()) usable.push([id, s.hotCopies]);
    return usable;
  }

  /**
   * Conditional insert on the shard's primary: fails if the code exists,
   * including as a tombstone, so a deleted alias cannot be re-registered by
   * someone else (link hijacking).
   * @param {object} record must have a `code`
   */
  async insert(record) {
    this.writes++;
    const set = this.shardFor(record.code);
    this.#touch(set.nodeIds()[0], 'write');
    if (set.primary.has(record.code)) throw new DuplicateKeyError(record.code);
    const row = { ...record };
    set.primary.set(record.code, row);
    set.pending.push([record.code, row]);
    this.#afterWrite(set);
  }

  /** @param {string} code @param {object} fields @returns {Promise<boolean>} */
  async update(code, fields) {
    this.writes++;
    const set = this.shardFor(code);
    this.#touch(set.nodeIds()[0], 'write');
    const row = set.primary.get(code);
    if (!row || row.deleted) return false;
    const next = { ...row, ...fields };
    set.primary.set(code, next);
    set.pending.push([code, next]);
    this.#dropHot(code);
    this.#afterWrite(set);
    return true;
  }

  /**
   * Deletes by writing a tombstone (kept so the code is never reused).
   * @param {string} code @param {number} [atMs]
   * @returns {Promise<boolean>} false if there was nothing to delete
   */
  async delete(code, atMs = this.clock.now()) {
    this.writes++;
    const set = this.shardFor(code);
    this.#touch(set.nodeIds()[0], 'write');
    const row = set.primary.get(code);
    if (!row || row.deleted) return false;
    const tomb = { code, deleted: true, deletedAt: new Date(atMs).toISOString() };
    set.primary.set(code, tomb);
    set.pending.push([code, tomb]);
    this.#dropHot(code);
    this.#afterWrite(set);
    return true;
  }

  #dropHot(code) {
    for (const s of this.sets.values()) s.hotCopies.delete(code);
  }

  /** Lets every follower catch up. @returns {number} ops applied */
  replicate() {
    let n = 0;
    for (const s of this.sets.values()) n += s.replicate();
    return n;
  }

  /** @returns {number} writes not yet on the followers (replication lag) */
  lag() {
    let n = 0;
    for (const s of this.sets.values()) n += s.pending.length;
    return n;
  }

  /** @returns {number} rows on primaries, tombstones included */
  size() {
    let n = 0;
    for (const s of this.sets.values()) n += s.primary.size;
    return n;
  }

  /**
   * Adds a shard and moves the keys it now owns (online rebalancing in a
   * real system copies first, then flips ownership, then deletes).
   * @param {string} name
   * @returns {{moved: number, total: number}}
   */
  addShard(name) {
    this.replicate();
    const fresh = new ReplicaSet(name, this.followerCount);
    this.sets.set(name, fresh);
    this.ring.add(name);
    let moved = 0;
    let total = 0;
    for (const [setName, set] of this.sets) {
      if (setName === name) continue;
      for (const [code, row] of [...set.primary]) {
        total++;
        if (this.ring.owner(code) !== name) continue;
        fresh.primary.set(code, row);
        for (const f of fresh.followers) f.set(code, row);
        set.primary.delete(code);
        for (const f of set.followers) f.delete(code);
        moved++;
      }
    }
    return { moved, total };
  }

  /** @returns {Object<string, number>} rows per shard (primaries) */
  distribution() {
    return Object.fromEntries([...this.sets].map(([n, s]) => [n, s.primary.size]));
  }
}
