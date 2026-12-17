/**
 * Consistent hashing: how keys (view sub-counters, video metadata rows,
 * upload sessions) are spread over a set of nodes, and how little moves
 * when a node is added.
 *
 * Each node is placed on a 32-bit ring at `vnodes` pseudo-random points
 * (virtual nodes). A key belongs to the first point clockwise from its own
 * hash. With many virtual nodes per node the share of keys per node is
 * close to even, and adding a node takes about 1/(N+1) of the keys, all
 * of them from the existing nodes (with `hash % N` almost every key would
 * move).
 * @module partition
 *
 * @author Animesh Kumar Dubey
 */

import { hash32 } from './errors.js';

/** A consistent hash ring with virtual nodes. */
export class HashRing {
  /** @type {{point: number, node: string}[]} sorted by point */
  #points = [];
  /** @type {Set<string>} */
  #nodes = new Set();

  /**
   * @param {{nodes?: string[], vnodes?: number}} [options]
   */
  constructor({ nodes = [], vnodes = 64 } = {}) {
    if (!Number.isInteger(vnodes) || vnodes < 1) throw new RangeError('vnodes must be a positive integer');
    this.vnodes = vnodes;
    for (const n of nodes) this.addNode(n);
  }

  /** @param {string} node */
  addNode(node) {
    if (this.#nodes.has(node)) return;
    this.#nodes.add(node);
    for (let i = 0; i < this.vnodes; i++) this.#points.push({ point: hash32(`${node}#vn${i}`), node });
    // Ties (two equal points) are broken by node name, so the order never
    // depends on insertion order.
    this.#points.sort((a, b) => a.point - b.point || (a.node < b.node ? -1 : 1));
  }

  /** @param {string} node */
  removeNode(node) {
    if (!this.#nodes.delete(node)) return;
    this.#points = this.#points.filter((p) => p.node !== node);
  }

  /** @returns {string[]} node names, sorted */
  nodes() {
    return [...this.#nodes].sort();
  }

  /**
   * @param {string} key
   * @returns {string} the node that owns `key`
   */
  owner(key) {
    if (this.#points.length === 0) throw new Error('the ring has no nodes');
    const h = hash32(key);
    let lo = 0;
    let hi = this.#points.length;
    while (lo < hi) {
      const mid = (lo + hi) >>> 1;
      if (this.#points[mid].point < h) lo = mid + 1;
      else hi = mid;
    }
    return this.#points[lo === this.#points.length ? 0 : lo].node;
  }
}
