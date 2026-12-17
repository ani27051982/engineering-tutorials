/**
 * The metadata service: namespaces partitioned over shards, each shard a
 * primary plus followers.
 *
 * Partitioning. The partition key is the namespace id (a user's drive or a
 * shared drive). Everything a request touches (a folder, its children, the
 * uniqueness index, the journal, the grants) is inside one namespace, so
 * every operation runs on exactly one shard with a local transaction and no
 * cross-shard coordination. A consistent-hash ring (64 virtual nodes per
 * shard) gives every namespace a default shard; a directory of overrides
 * pins namespaces that were moved, so the router is "directory first, then
 * ring". Adding a shard moves about 1/(N+1) of the namespaces.
 *
 * Skew. Users are not equal: a busy shared drive with hundreds of members
 * can carry more load than thousands of personal drives, and one namespace
 * cannot be split. `rebalance` moves the other namespaces off a hot shard
 * (so the hot one ends up alone) and journal reads, the bulk of a hot
 * namespace's traffic, go to followers.
 *
 * Moving a namespace copies it, then flips the directory entry. Writes
 * during the copy get 503 (retryable) instead of being lost on the old
 * shard; journal sequence numbers move with the namespace, so every
 * client's cursor stays valid.
 *
 * Consistency. Writes go to the shard primary, which serializes them: strong
 * consistency inside a namespace (that is what makes path uniqueness and
 * the version check safe). Followers apply journal entries later. A journal
 * read may go to a follower only if that follower has applied at least the
 * sequence number the client asks for (its cursor or its last write):
 * read-your-writes, while most reads still leave the primary alone. The
 * "any" policy shows the anomaly this prevents.
 * @module metadata
 *
 * @author Animesh Kumar Dubey
 */

import { systemClock } from './clock.js';
import { StorageError } from './errors.js';
import { Namespace } from './namespace.js';

/**
 * 32-bit FNV-1a with a murmur3 finalizer, for the hash ring.
 * @param {string} s
 * @returns {number}
 */
export function fnv1a32(s) {
  let h = 0x811c9dc5;
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 0x01000193);
  }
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
    this.points = [];
    this.nodes = new Set();
    for (const n of nodes) this.add(n);
  }

  /** @param {string} node */
  add(node) {
    if (this.nodes.has(node)) return;
    this.nodes.add(node);
    for (let v = 0; v < this.vnodes; v++) this.points.push({ hash: fnv1a32(`${node}#${v}`), node });
    this.points.sort((a, b) => a.hash - b.hash || (a.node < b.node ? -1 : 1));
  }

  /** @param {string} key @returns {string} */
  owner(key) {
    if (this.points.length === 0) throw new Error('empty ring');
    const h = fnv1a32(key);
    let lo = 0;
    let hi = this.points.length;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (this.points[mid].hash < h) lo = mid + 1;
      else hi = mid;
    }
    return this.points[lo % this.points.length].node;
  }
}

/** Namespaces on shards, with followers, routing, moves and rebalancing. */
export class MetadataCluster {
  /**
   * @param {object} [options]
   * @param {number|string[]} [options.shards=4] count or ids
   * @param {number} [options.followers=2] followers per shard
   * @param {number} [options.vnodes=64]
   * @param {'sync'|'manual'} [options.replication='sync'] followers apply each write at once, or only on replicate()
   * @param {{now(): number}} [options.clock]
   * @param {object} options.blocks block store (reference counts)
   * @param {number} [options.journalLimit]
   */
  constructor({ shards = 4, followers = 2, vnodes = 64, replication = 'sync', clock = systemClock, blocks, journalLimit } = {}) {
    const ids = Array.isArray(shards) ? shards : Array.from({ length: shards }, (_, i) => `m${i}`);
    Object.assign(this, { followerCount: followers, replication, clock, blocks, journalLimit });
    this.ring = new HashRing({ nodes: ids, vnodes });
    /** @type {Map<string, string>} namespace -> shard, for moved namespaces */
    this.directory = new Map();
    /** @type {Map<string, {id: string, primary: string, followers: {id: string, applied: Map<string, number>}[], namespaces: Map<string, Namespace>}>} */
    this.shards = new Map();
    for (const id of ids) this.#addShardState(id);
    /** @type {Set<string>} namespaces being moved (writes refused) */
    this.moving = new Set();
    /** @type {Map<string, number>} node id -> operations served */
    this.nodeOps = new Map();
    /** @type {Map<string, number>} namespace -> operations */
    this.namespaceOps = new Map();
    this.primaryFallbacks = 0;
    this.namespacesMoved = 0;
    this.rr = 0;
  }

  #addShardState(id) {
    this.shards.set(id, {
      id, primary: `${id}/p`, namespaces: new Map(),
      followers: Array.from({ length: this.followerCount }, (_, i) => ({ id: `${id}/f${i + 1}`, applied: new Map() })),
    });
  }

  /** @param {string} ns @returns {string} the shard that owns the namespace */
  shardFor(ns) {
    return this.directory.get(ns) ?? this.ring.owner(ns);
  }

  #count(nodeId, ns) {
    this.nodeOps.set(nodeId, (this.nodeOps.get(nodeId) ?? 0) + 1);
    this.namespaceOps.set(ns, (this.namespaceOps.get(ns) ?? 0) + 1);
  }

  /**
   * @param {string} ns
   * @returns {Namespace}
   * @throws {StorageError} 404 if unknown
   */
  get(ns) {
    const n = this.shards.get(this.shardFor(ns)).namespaces.get(ns);
    if (!n) throw new StorageError(404, 'namespace not found');
    return n;
  }

  /** @param {string} ns */
  has(ns) {
    return this.shards.get(this.shardFor(ns)).namespaces.has(ns);
  }

  /** @returns {string[]} every namespace id */
  namespaceIds() {
    return [...this.shards.values()].flatMap((s) => [...s.namespaces.keys()]);
  }

  /**
   * Creates a namespace on its shard.
   * @param {string} ns
   * @param {{kind: 'user'|'shared', owner: string, name?: string}} options
   * @returns {Namespace}
   */
  create(ns, { kind, owner, name }) {
    const shard = this.shards.get(this.shardFor(ns));
    if (shard.namespaces.has(ns)) throw new StorageError(409, 'namespace exists');
    const n = new Namespace({ id: ns, kind, owner, name, clock: this.clock, blocks: this.blocks, ...(this.journalLimit ? { journalLimit: this.journalLimit } : {}) });
    shard.namespaces.set(ns, n);
    for (const f of shard.followers) f.applied.set(ns, 0);
    return n;
  }

  /**
   * Runs a write on the namespace's primary.
   * @template T
   * @param {string} ns
   * @param {(n: Namespace) => T} fn
   * @returns {T}
   * @throws {StorageError} 503 while the namespace is being moved
   */
  write(ns, fn) {
    if (this.moving.has(ns)) throw new StorageError(503, 'namespace is moving to another shard, retry');
    const shard = this.shards.get(this.shardFor(ns));
    const n = this.get(ns);
    this.#count(shard.primary, ns);
    const result = fn(n);
    if (this.replication === 'sync') for (const f of shard.followers) f.applied.set(ns, n.seq);
    return result;
  }

  /**
   * A read on the primary (strongly consistent: listings, permission checks).
   * @template T
   * @param {string} ns
   * @param {(n: Namespace) => T} fn
   * @returns {T}
   */
  read(ns, fn) {
    const shard = this.shards.get(this.shardFor(ns));
    this.#count(shard.primary, ns);
    return fn(this.get(ns));
  }

  /**
   * The node that should serve a journal read.
   * @param {string} ns
   * @param {{minSeq?: number, policy?: 'primary'|'follower'|'any'}} [options]
   *   follower: a follower that has applied at least minSeq, else the primary
   *   (read-your-writes); any: a follower whatever it has applied (stale reads
   *   possible); primary: always the primary
   * @returns {string} node id
   */
  pickReader(ns, { minSeq = 0, policy = 'follower' } = {}) {
    const shard = this.shards.get(this.shardFor(ns));
    if (policy === 'primary' || shard.followers.length === 0) return shard.primary;
    const start = this.rr++;
    for (let i = 0; i < shard.followers.length; i++) {
      const f = shard.followers[(start + i) % shard.followers.length];
      if (policy === 'any' || (f.applied.get(ns) ?? 0) >= minSeq) return f.id;
    }
    this.primaryFallbacks++;
    return shard.primary;
  }

  /**
   * Reads journal entries after `after` from a given node (as chosen by
   * pickReader). A follower only has entries up to what it applied.
   * @param {string} nodeId
   * @param {string} ns
   * @param {number} after
   * @param {{limit?: number}} [options]
   * @returns {{entries: object[], seq: number, hasMore: boolean, servedBy: string}}
   */
  readJournalFrom(nodeId, ns, after, { limit } = {}) {
    const shard = this.shards.get(this.shardFor(ns));
    const n = this.get(ns);
    this.#count(nodeId, ns);
    // A cursor the primary has not reached is a client bug, wherever the read lands.
    if (Number.isInteger(after) && after > n.seq) throw new StorageError(400, 'cursor is ahead of the journal');
    const follower = shard.followers.find((f) => f.id === nodeId);
    const upTo = follower ? Math.min(follower.applied.get(ns) ?? 0, n.seq) : n.seq;
    // A follower behind the cursor has nothing newer to say.
    if (after > upTo) return { entries: [], seq: after, hasMore: false, servedBy: nodeId };
    return { ...n.entriesSince(after, { limit, upTo }), servedBy: nodeId };
  }

  /**
   * pickReader + readJournalFrom.
   * @param {string} ns @param {number} after
   * @param {{minSeq?: number, policy?: string, limit?: number}} [options]
   */
  readJournal(ns, after, { minSeq = after, policy = 'follower', limit } = {}) {
    return this.readJournalFrom(this.pickReader(ns, { minSeq, policy }), ns, after, { limit });
  }

  /**
   * Followers catch up (all namespaces, or one up to a sequence number).
   * @param {{ns?: string, upTo?: number}} [options]
   */
  replicate({ ns, upTo } = {}) {
    for (const shard of this.shards.values()) {
      for (const [id, n] of shard.namespaces) {
        if (ns !== undefined && id !== ns) continue;
        const target = Math.min(upTo ?? n.seq, n.seq);
        for (const f of shard.followers) if ((f.applied.get(id) ?? 0) < target) f.applied.set(id, target);
      }
    }
  }

  /** @param {string} ns @returns {number} entries the slowest follower is behind */
  lag(ns) {
    const shard = this.shards.get(this.shardFor(ns));
    const n = this.get(ns);
    return Math.max(0, ...shard.followers.map((f) => n.seq - (f.applied.get(ns) ?? 0)));
  }

  // -- moves and rebalancing -----------------------------------------------------

  /** Starts moving a namespace: from now on its writes get 503. */
  beginMove(ns) {
    this.get(ns);
    this.moving.add(ns);
  }

  /**
   * Finishes a move: the copy lands on `to`, the directory points there.
   * @param {string} ns @param {string} to shard id
   */
  finishMove(ns, to) {
    const from = this.shards.get(this.shardFor(ns));
    const target = this.shards.get(to);
    if (!target) throw new StorageError(400, `unknown shard ${to}`);
    const n = from.namespaces.get(ns);
    if (from !== target) {
      target.namespaces.set(ns, n);
      from.namespaces.delete(ns);
      for (const f of from.followers) f.applied.delete(ns);
      // The copy is complete when the flip happens, so the new followers are current.
      for (const f of target.followers) f.applied.set(ns, n.seq);
      if (this.ring.owner(ns) === to) this.directory.delete(ns);
      else this.directory.set(ns, to);
      this.namespacesMoved++;
    }
    this.moving.delete(ns);
  }

  /** @param {string} ns @param {string} to */
  moveNamespace(ns, to) {
    this.beginMove(ns);
    this.finishMove(ns, to);
  }

  /**
   * Adds a shard; namespaces the ring now maps to it move there (moved
   * namespaces pinned in the directory stay put).
   * @param {string} id
   * @returns {number} namespaces moved
   */
  addShard(id) {
    this.#addShardState(id);
    this.ring.add(id);
    let moved = 0;
    for (const shard of this.shards.values()) {
      for (const ns of [...shard.namespaces.keys()]) {
        if (this.directory.has(ns)) continue;
        if (this.ring.owner(ns) === id && shard.id !== id) {
          // The ring already points at the new shard; pin the old home during the copy.
          this.directory.set(ns, shard.id);
          this.moveNamespace(ns, id);
          moved++;
        }
      }
    }
    return moved;
  }

  /** @param {Map<string, number>} load per namespace @returns {Map<string, number>} per shard */
  shardLoad(load) {
    const out = new Map([...this.shards.keys()].map((id) => [id, 0]));
    for (const [ns, n] of load) if (this.has(ns)) out.set(this.shardFor(ns), out.get(this.shardFor(ns)) + n);
    return out;
  }

  /**
   * Plans moves that bring the busiest shard towards the mean: repeatedly
   * move a namespace from the busiest shard to the least busy one when that
   * lowers the larger of the two. A namespace bigger than the gap is never
   * moved (it would only move the hot spot), so a hot namespace ends up
   * alone on its shard.
   * @param {{load?: Map<string, number>, maxOverMean?: number, maxMoves?: number}} [options]
   * @returns {{ns: string, from: string, to: string, load: number}[]}
   */
  planRebalance({ load = this.namespaceOps, maxOverMean = 1.1, maxMoves = 100 } = {}) {
    const shardLoad = this.shardLoad(load);
    const home = new Map(this.namespaceIds().map((ns) => [ns, this.shardFor(ns)]));
    const mean = [...shardLoad.values()].reduce((a, b) => a + b, 0) / shardLoad.size;
    const moves = [];
    while (moves.length < maxMoves) {
      const sorted = [...shardLoad].sort((a, b) => b[1] - a[1] || (a[0] < b[0] ? -1 : 1));
      const [hot, hotLoad] = sorted[0];
      const [cold, coldLoad] = sorted.at(-1);
      if (hotLoad <= maxOverMean * mean) break;
      const candidates = [...home].filter(([ns, s]) => s === hot && (load.get(ns) ?? 0) > 0)
        .map(([ns]) => [ns, load.get(ns)]).sort((a, b) => b[1] - a[1] || (a[0] < b[0] ? -1 : 1));
      // Moving l lowers the pair's maximum only if cold + l < hot (and the
      // sum of squares falls, so this always terminates).
      const pick = candidates.find(([, l]) => coldLoad + l < hotLoad);
      if (!pick) break;
      const [ns, l] = pick;
      moves.push({ ns, from: hot, to: cold, load: l });
      home.set(ns, cold);
      shardLoad.set(hot, hotLoad - l);
      shardLoad.set(cold, coldLoad + l);
    }
    return moves;
  }

  /** @returns {{shards: number, namespaces: number, nodes: number, moved: number, primaryFallbacks: number}} */
  stats() {
    return {
      shards: this.shards.size, namespaces: this.namespaceIds().length, nodes: this.shards.size * (1 + this.followerCount),
      moved: this.namespacesMoved, primaryFallbacks: this.primaryFallbacks,
    };
  }
}
