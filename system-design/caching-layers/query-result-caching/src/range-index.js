/**
 * An index over cached queries, asked the other way round. A database index
 * takes a query and finds rows. This one takes a row and finds the queries
 * whose price range contains it (a "stabbing" query).
 *
 * It is a segment tree over the price domain 0 .. 2^20 - 1. A range is cut
 * into at most 2 x 20 aligned blocks and stored at those nodes. A price
 * looks at the 21 nodes from its leaf up to the root. Every range that
 * contains the price is stored on that path exactly once, so the cost is 21
 * nodes plus the matches, however many other queries are cached. Only nodes
 * in use take memory (a Map, not an array of two million slots).
 * @module range-index
 *
 * @author Animesh Kumar Dubey
 */

import { MAX_PRICE } from './query.js';

const LEAVES = MAX_PRICE + 1;

/** How many tree nodes one lookup reads. */
export const NODES_PER_STAB = Math.log2(LEAVES) + 1;

/** Price ranges with one owner each; owners are compared by identity. */
export class RangeIndex {
  constructor() {
    this.nodes = new Map(); // node number -> Set of owners
  }

  /** Registers `owner` for every price from `lo` to `hi`, both inclusive. */
  add(lo, hi, owner) {
    for (const n of blocks(lo, hi)) {
      if (!this.nodes.has(n)) this.nodes.set(n, new Set());
      this.nodes.get(n).add(owner);
    }
  }

  /** Undoes `add` with the same arguments. */
  remove(lo, hi, owner) {
    for (const n of blocks(lo, hi)) {
      const owners = this.nodes.get(n);
      owners.delete(owner);
      if (owners.size === 0) this.nodes.delete(n); // or empty nodes pile up as queries come and go
    }
  }

  /** Adds to `out` every owner whose range contains `price`. */
  stab(price, out) {
    for (let n = price + LEAVES; n >= 1; n >>= 1) for (const owner of this.nodes.get(n) ?? []) out.add(owner);
  }
}

/** The canonical nodes that exactly cover lo..hi (heap numbering, root = 1). */
export function blocks(lo, hi) {
  const out = [];
  for (let l = lo + LEAVES, r = hi + LEAVES + 1; l < r; l >>= 1, r >>= 1) {
    if (l & 1) out.push(l++);
    if (r & 1) out.push(--r);
  }
  return out;
}
