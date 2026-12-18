/**
 * Hashing and routing: which partition owns a key.
 *
 * Carts are partitioned by user id, orders by order id and stock by
 * `sku:warehouse:bucket`. Every store in the lesson routes keys with a
 * consistent-hash ring (virtual nodes), so adding a partition moves about
 * 1 / (N + 1) of the keys. `moduloRoute` is the naive alternative
 * (hash mod N), kept to show that it moves almost every key on a resize.
 * @module hash
 *
 * Author: Animesh Kumar Dubey
 */

/**
 * FNV-1a over UTF-16 code units, finished with the murmur3 fmix32 mixer so
 * keys that differ in one character spread evenly on the ring.
 * @param {string} s
 * @returns {number} unsigned 32-bit
 */
export function hash32(s) {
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

/** A consistent-hash ring with virtual nodes. */
export class HashRing {
  /** @param {number} [vnodes=64] points per node */
  constructor(vnodes = 64) {
    this.vnodes = vnodes;
    this.points = []; // sorted {h, node}
    this.nodes = [];
  }

  /** @param {string} node */
  add(node) {
    if (this.nodes.includes(node)) return;
    this.nodes.push(node);
    for (let v = 0; v < this.vnodes; v++) this.points.push({ h: hash32(`${node}#${v}`), node });
    this.points.sort((a, b) => a.h - b.h || (a.node < b.node ? -1 : 1));
  }

  /** @param {string} node */
  remove(node) {
    this.nodes = this.nodes.filter((n) => n !== node);
    this.points = this.points.filter((p) => p.node !== node);
  }

  /**
   * The node that owns `key`: the first point clockwise from its hash.
   * @param {string} key
   * @returns {string}
   */
  route(key) {
    const pts = this.points;
    if (pts.length === 0) throw new Error('empty ring');
    const h = hash32(key);
    let lo = 0;
    let hi = pts.length;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (pts[mid].h < h) lo = mid + 1;
      else hi = mid;
    }
    return pts[lo === pts.length ? 0 : lo].node;
  }
}

/**
 * hash mod N: simple and even, but growing from N to N + 1 partitions
 * moves about N / (N + 1) of the keys.
 * @param {string} key
 * @param {number} n
 * @returns {number}
 */
export function moduloRoute(key, n) {
  return hash32(key) % n;
}

/**
 * Share of keys whose owner changes between two routers.
 * @param {string[]} keys
 * @param {(k: string) => string|number} before
 * @param {(k: string) => string|number} after
 * @returns {{moved: number, total: number, movedPct: number}}
 */
export function keyMovement(keys, before, after) {
  let moved = 0;
  for (const k of keys) if (before(k) !== after(k)) moved++;
  return { moved, total: keys.length, movedPct: keys.length ? Math.round((10_000 * moved) / keys.length) / 100 : 0 };
}
