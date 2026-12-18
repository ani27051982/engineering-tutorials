/**
 * Key routing for the sharded session store: a 32-bit hash, a consistent
 * hash ring with virtual nodes, and the naive `hash mod N` router it is
 * compared with. A session key (`sess:{sid}`) or a cart key
 * (`cart:{user}`) is routed to one shard; when a shard is added, the ring
 * moves about 1/N of the keys, `mod N` moves most of them (which, for a
 * session store, logs those users out or empties their carts unless the
 * keys are copied first).
 * @module hash
 *
 * Author: Animesh Kumar Dubey
 */

/**
 * FNV-1a over UTF-16 code units, then the murmur3 finaliser so that keys
 * that differ only at the end still spread over the whole 32-bit range.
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

/** A consistent hash ring: each node owns `vnodes` points. */
export class HashRing {
  /**
   * @param {string[]} [nodes]
   * @param {number} [vnodes=128]
   */
  constructor(nodes = [], vnodes = 128) {
    this.vnodes = vnodes;
    this.nodes = [];
    this.points = []; // sorted [{h, node}]
    for (const n of nodes) this.add(n);
  }

  /** @param {string} node */
  add(node) {
    if (this.nodes.includes(node)) return;
    this.nodes.push(node);
    for (let i = 0; i < this.vnodes; i++) this.points.push({ h: hash32(`${node}#${i}`), node });
    this.points.sort((a, b) => a.h - b.h || (a.node < b.node ? -1 : 1));
  }

  /** @param {string} node */
  remove(node) {
    this.nodes = this.nodes.filter((n) => n !== node);
    this.points = this.points.filter((p) => p.node !== node);
  }

  /**
   * The first point clockwise from the key's hash.
   * @param {string} key
   * @returns {string}
   */
  nodeFor(key) {
    const p = this.points;
    if (p.length === 0) throw new Error('empty ring');
    const h = hash32(key);
    let lo = 0;
    let hi = p.length;
    while (lo < hi) {
      const mid = (lo + hi) >> 1;
      if (p[mid].h < h) lo = mid + 1;
      else hi = mid;
    }
    return p[lo === p.length ? 0 : lo].node;
  }
}

/** `hash(key) mod N`: what most people write first. */
export class ModuloRouter {
  /** @param {string[]} [nodes] */
  constructor(nodes = []) {
    this.nodes = [...nodes];
  }

  add(node) {
    if (!this.nodes.includes(node)) this.nodes.push(node);
  }

  remove(node) {
    this.nodes = this.nodes.filter((n) => n !== node);
  }

  nodeFor(key) {
    if (this.nodes.length === 0) throw new Error('no nodes');
    return this.nodes[hash32(key) % this.nodes.length];
  }
}

/**
 * Share of `keys` whose owner changes when `change` is applied to a copy
 * of the router.
 * @param {() => HashRing|ModuloRouter} make builds the "before" router
 * @param {(r: HashRing|ModuloRouter) => void} change
 * @param {string[]} keys
 * @returns {{moved: number, total: number, movedPct: number}}
 */
export function movedKeys(make, change, keys) {
  const before = make();
  const after = make();
  change(after);
  let moved = 0;
  for (const k of keys) if (before.nodeFor(k) !== after.nodeFor(k)) moved++;
  return { moved, total: keys.length, movedPct: Math.round((1000 * moved) / keys.length) / 10 };
}
