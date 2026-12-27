/**
 * A point of presence (PoP): several cache servers in one building behind
 * a layer-4/7 load balancer. If the balancer sprayed requests at random,
 * every server would cache every hot object (N copies, 1/N of the useful
 * capacity) and miss N times per object. So the balancer routes by the
 * cache key on a consistent-hash ring: each object lives on one server, the
 * PoP's memory adds up, and adding or losing a server moves only about 1/N
 * of the keys (hash mod N would move almost all of them and empty the PoP).
 *
 * Hot keys: one object can take 10% of a PoP's requests, all landing on
 * the one server that owns it. `HotKeyDetector` counts requests per key in
 * a window; a key above a share of the last window is served by its first
 * `replicas` servers on the ring in turn, each with its own copy. That
 * costs a few extra upstream fills and spreads the load.
 *
 * A server that refuses connections is taken out of the ring (its keys
 * move to their next server) and the request is retried there once. Nothing
 * here puts it back: call `addServer` when it is healthy again (a real load
 * balancer does that with health checks).
 * @module pop
 *
 * @author Animesh Kumar Dubey
 */

import { UpstreamError } from './edge.js';

/** FNV-1a 32-bit with a murmur3 finaliser: fast, deterministic. */
export function fnv1a32(text) {
  let h = 0x811c9dc5;
  for (let i = 0; i < text.length; i++) {
    h ^= text.charCodeAt(i);
    h = Math.imul(h, 0x01000193) >>> 0;
  }
  h ^= h >>> 16;
  h = Math.imul(h, 0x85ebca6b) >>> 0;
  h ^= h >>> 13;
  h = Math.imul(h, 0xc2b2ae35) >>> 0;
  h ^= h >>> 16;
  return h >>> 0;
}

/** Consistent hashing with virtual nodes. */
export class HashRing {
  /** @param {string[]} [nodes] @param {{vnodes?: number}} [o] */
  constructor(nodes = [], { vnodes = 160 } = {}) {
    this.vnodes = vnodes;
    this.points = [];
    this.nodes = new Set();
    for (const n of nodes) this.add(n);
  }

  add(node) {
    if (this.nodes.has(node)) return;
    this.nodes.add(node);
    for (let v = 0; v < this.vnodes; v++) this.points.push({ h: fnv1a32(`${node}#${v}`), node });
    this.points.sort((a, b) => a.h - b.h || (a.node < b.node ? -1 : 1));
  }

  remove(node) {
    if (!this.nodes.delete(node)) return;
    this.points = this.points.filter((p) => p.node !== node);
  }

  #index(key) {
    const h = fnv1a32(key);
    let lo = 0;
    let hi = this.points.length;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (this.points[mid].h < h) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  }

  /** @param {string} key @returns {string} the owner */
  nodeFor(key) {
    if (this.points.length === 0) throw new Error('empty ring');
    return this.points[this.#index(key) % this.points.length].node;
  }

  /** The first `n` distinct nodes clockwise from the key. @returns {string[]} */
  nodesFor(key, n) {
    const out = [];
    const start = this.#index(key);
    for (let i = 0; i < this.points.length && out.length < Math.min(n, this.nodes.size); i++) {
      const node = this.points[(start + i) % this.points.length].node;
      if (!out.includes(node)) out.push(node);
    }
    return out;
  }
}

/** Counts requests per key in fixed windows; a key is hot when it had at least `share` of the last full window. */
export class HotKeyDetector {
  /** @param {{now(): number}} timers @param {{windowMs?: number, share?: number, minRequests?: number}} [o] */
  constructor(timers, { windowMs = 1000, share = 0.05, minRequests = 50 } = {}) {
    Object.assign(this, { timers, windowMs, share, minRequests });
    this.windowStart = timers.now();
    this.counts = new Map();
    this.total = 0;
    this.hot = new Set();
  }

  #roll() {
    const now = this.timers.now();
    if (now - this.windowStart < this.windowMs) return;
    this.hot = new Set();
    if (this.total >= this.minRequests) {
      for (const [k, n] of this.counts) if (n / this.total >= this.share) this.hot.add(k);
    }
    this.counts = new Map();
    this.total = 0;
    this.windowStart = now - ((now - this.windowStart) % this.windowMs);
  }

  /** Records one request. @returns {boolean} whether the key is hot now */
  record(key) {
    this.#roll();
    this.counts.set(key, (this.counts.get(key) ?? 0) + 1);
    this.total++;
    return this.hot.has(key);
  }
}

export class Pop {
  /**
   * @param {object} o
   * @param {string} o.id @param {string} o.region
   * @param {object} o.timers
   * @param {(serverId: string) => import('./edge.js').EdgeCache} o.makeServer
   * @param {number} [o.servers]
   * @param {number} [o.vnodes]
   * @param {{replicas?: number, share?: number, windowMs?: number, minRequests?: number}|null} [o.hotKeys] null: off
   * @param {'hash'|'random'} [o.routing] 'random' is the naive balancer (for comparison)
   * @param {() => number} [o.rand]
   */
  constructor({ id, region, timers, makeServer, servers = 4, vnodes = 160, hotKeys = null, routing = 'hash', rand = Math.random }) {
    Object.assign(this, { id, region, timers, makeServer, routing, rand });
    this.servers = new Map();
    this.ring = new HashRing([], { vnodes });
    this.served = new Map(); // server id -> requests routed to it
    this.hot = hotKeys ? new HotKeyDetector(timers, hotKeys) : null;
    this.replicas = hotKeys?.replicas ?? 2;
    this.spread = 0;
    this.failovers = 0;
    for (let i = 1; i <= servers; i++) this.addServer(`${id}-${i}`);
  }

  addServer(serverId) {
    const s = this.makeServer(serverId);
    this.servers.set(serverId, s);
    this.ring.add(serverId);
    this.served.set(serverId, this.served.get(serverId) ?? 0);
    return s;
  }

  /** Removes a server from the ring (it stays in `servers` for its stats). */
  removeServer(serverId) {
    this.ring.remove(serverId);
  }

  /** The server a request goes to. */
  route(req) {
    if (this.routing === 'random') {
      const live = [...this.ring.nodes];
      return this.servers.get(live[Math.floor(this.rand() * live.length)]);
    }
    const any = this.servers.values().next().value;
    const key = any.keyOf(req);
    if (this.hot && this.hot.record(key)) {
      const owners = this.ring.nodesFor(key, this.replicas);
      this.spread++;
      return this.servers.get(owners[this.spread % owners.length]);
    }
    return this.servers.get(this.ring.nodeFor(key));
  }

  async handle(req) {
    let server = this.route(req);
    for (let attempt = 0; ; attempt++) {
      this.served.set(server.name, this.served.get(server.name) + 1);
      try {
        return await server.handle(req);
      } catch (err) {
        if (!(err instanceof UpstreamError) || attempt > 0 || this.ring.nodes.size <= 1) throw err;
        // Health check failed: take it out; only its keys move.
        this.failovers++;
        this.ring.remove(server.name);
        server = this.route(req);
      }
    }
  }

  purgeUrl(host, url, o) {
    let n = 0;
    for (const s of this.servers.values()) n += s.purgeUrl(host, url, o);
    return n;
  }

  purgeTag(tag, o) {
    let n = 0;
    for (const s of this.servers.values()) n += s.purgeTag(tag, o);
    return n;
  }

  /** Sum of every server's counters. */
  stats() {
    const out = {};
    for (const s of this.servers.values()) for (const [k, v] of Object.entries(s.stats)) out[k] = (out[k] ?? 0) + v;
    return out;
  }
}
