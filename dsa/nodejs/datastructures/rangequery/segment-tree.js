/**
 * Segment tree over an integer array: range SUM and range MIN queries plus
 * point assignment, all in O(log n).
 *
 * Shape: a binary tree where every node covers a contiguous segment `[lo, hi]`
 * of the array. The root covers everything; a node's left child covers the
 * left half `[lo, mid]`, its right child `[mid + 1, hi]`; leaves cover one
 * element. Each node stores the sum and the minimum of its segment.
 *
 * Storage: the usual implicit array layout (root at 1, children of `k` at
 * `2k` and `2k + 1`). For n that is not a power of two the tree is not
 * complete, and the last level can reach index ~4n, hence arrays of size 4n.
 *
 * - Query `[l, r]`: start at the root. A node entirely inside the range
 *   answers with its stored value; a node entirely outside contributes nothing;
 *   a node that overlaps partly asks both children. At most ~4 nodes per level
 *   are visited, so O(log n).
 * - `update(i, value)` ASSIGNS `a[i] = value`: replace the leaf, then recompute
 *   every ancestor from its two children on the way back up. (Adding the value
 *   instead is a common bug: updating the same index twice would double count.)
 *
 * Recursion depth is about log2(n), so there is no stack risk.
 *
 * @module datastructures/rangequery/segment-tree
 *
 * @author Animesh Kumar Dubey
 */
import { checkInclusiveRange, checkRangeIndex, copyIntegers } from './range-checks.js';

/**
 * Segment tree with range sum, range min and point assignment.
 *
 * | operation                   | time      |
 * |-----------------------------|-----------|
 * | constructor (build)         | O(n)      |
 * | rangeSum / rangeMin         | O(log n)  |
 * | update                      | O(log n)  |
 * | get / size                  | O(1)      |
 * | toList                      | O(n)      |
 * | space                       | O(4n)     |
 */
export class SegmentTree {
  /** @type {number[]} plain copy of the array, for get/toList */
  #values;
  /** @type {number[]} segment sums, node k at index k (index 0 unused) */
  #sum;
  /** @type {number[]} segment minimums, same layout */
  #min;

  /**
   * Builds the tree bottom-up in O(n). The input array is copied.
   * @param {Iterable<number>} [values] integers; may be empty
   * @throws {RangeError} if a value is not an integer
   */
  constructor(values = []) {
    this.#values = copyIntegers(values);
    const n = this.#values.length;
    this.#sum = new Array(Math.max(4 * n, 1)).fill(0);
    this.#min = new Array(Math.max(4 * n, 1)).fill(Infinity);
    if (n > 0) this.#build(1, 0, n - 1);
  }

  /**
   * `a[l] + ... + a[r]` (inclusive). O(log n).
   * @param {number} l
   * @param {number} r
   * @returns {number}
   * @throws {RangeError} on a bad range (any range on an empty tree is bad)
   */
  rangeSum(l, r) {
    checkInclusiveRange(l, r, this.#values.length);
    return this.#query(this.#sum, (a, b) => a + b, 0, 1, 0, this.#values.length - 1, l, r);
  }

  /**
   * `min(a[l..r])` (inclusive). O(log n).
   * @param {number} l
   * @param {number} r
   * @returns {number}
   * @throws {RangeError} on a bad range
   */
  rangeMin(l, r) {
    checkInclusiveRange(l, r, this.#values.length);
    return this.#query(this.#min, Math.min, Infinity, 1, 0, this.#values.length - 1, l, r);
  }

  /**
   * ASSIGNS `a[index] = value` and fixes every segment above it. O(log n).
   * @param {number} index
   * @param {number} value integer
   * @returns {void}
   * @throws {RangeError} on a bad index or a non-integer value
   */
  update(index, value) {
    checkRangeIndex(index, this.#values.length);
    if (!Number.isSafeInteger(value)) throw new RangeError(`value must be an integer, got ${value}`);
    this.#values[index] = value;
    this.#assign(1, 0, this.#values.length - 1, index, value);
  }

  /**
   * Current `a[index]`. O(1).
   * @param {number} index
   * @returns {number}
   * @throws {RangeError} on a bad index
   */
  get(index) {
    checkRangeIndex(index, this.#values.length);
    return this.#values[index];
  }

  /**
   * Number of elements. O(1).
   * @returns {number}
   */
  size() {
    return this.#values.length;
  }

  /**
   * Copy of the current array. O(n).
   * @returns {number[]}
   */
  toList() {
    return [...this.#values];
  }

  /**
   * @param {number} node
   * @param {number} lo
   * @param {number} hi
   */
  #build(node, lo, hi) {
    if (lo === hi) {
      this.#sum[node] = this.#values[lo];
      this.#min[node] = this.#values[lo];
      return;
    }
    const mid = (lo + hi) >> 1;
    this.#build(2 * node, lo, mid);
    this.#build(2 * node + 1, mid + 1, hi);
    this.#pull(node);
  }

  /**
   * @param {number} node
   * @param {number} lo
   * @param {number} hi
   * @param {number} index
   * @param {number} value
   */
  #assign(node, lo, hi, index, value) {
    if (lo === hi) {
      this.#sum[node] = value; // assignment, not +=
      this.#min[node] = value;
      return;
    }
    const mid = (lo + hi) >> 1;
    if (index <= mid) this.#assign(2 * node, lo, mid, index, value);
    else this.#assign(2 * node + 1, mid + 1, hi, index, value);
    this.#pull(node);
  }

  /**
   * Recomputes a node from its two children.
   * @param {number} node
   */
  #pull(node) {
    this.#sum[node] = this.#sum[2 * node] + this.#sum[2 * node + 1];
    this.#min[node] = Math.min(this.#min[2 * node], this.#min[2 * node + 1]);
  }

  /**
   * Combines the stored values of the nodes covering `[l, r]` inside `[lo, hi]`.
   * @param {number[]} store `#sum` or `#min`
   * @param {(a: number, b: number) => number} combine
   * @param {number} identity combine(identity, x) === x
   * @param {number} node
   * @param {number} lo
   * @param {number} hi
   * @param {number} l
   * @param {number} r
   * @returns {number}
   */
  #query(store, combine, identity, node, lo, hi, l, r) {
    if (r < lo || hi < l) return identity; // disjoint
    if (l <= lo && hi <= r) return store[node]; // fully covered
    const mid = (lo + hi) >> 1;
    return combine(
      this.#query(store, combine, identity, 2 * node, lo, mid, l, r),
      this.#query(store, combine, identity, 2 * node + 1, mid + 1, hi, l, r),
    );
  }
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link SegmentTree} and the `FenwickTree` variant in this folder: range sums
 * (and range minimums for the segment tree), point updates, prefix sums, and the errors for a
 * bad range or a non-integer value.
 *
 * Run from `dsa/nodejs`: `node datastructures/rangequery/segment-tree.js`
 *
 * @returns {Promise<void>}
 */
async function main() {
  // Loaded lazily so importing this module never loads the Fenwick lesson.
  const { FenwickTree } = await import('./fenwick-tree.js');
  /** @param {unknown} v @returns {string} one-line, readable form of a demo value */
  const show = (v) =>
    Array.isArray(v)
      ? `[${v.map(show).join(', ')}]`
      : v !== null && typeof v === 'object'
        ? `{ ${Object.entries(v).map(([k, x]) => `${k}: ${show(x)}`).join(', ')} }`
        : typeof v === 'number' ? String(v) : (JSON.stringify(v) ?? String(v));
  /**
   * Prints `label -> result`, or `label -> error: <name>: <message>` when the call throws,
   * so the demo can show error paths without stopping.
   * @param {string} label
   * @param {() => unknown} fn
   */
  const run = (label, fn) => {
    try {
      console.log(`${label} -> ${show(fn())}`);
    } catch (err) {
      console.log(`${label} -> error: ${err instanceof Error ? `${err.name}: ${err.message}` : String(err)}`);
    }
  };

  const values = [5, 2, 6, 1, 3, 4];
  console.log('== Segment tree ==');
  const seg = new SegmentTree(values);
  console.log(`new SegmentTree(${show(values)}) -> size ${seg.size()}`);
  // Each node stores the sum and min of its segment, so a query combines O(log n) nodes.
  run('rangeSum(1, 3), rangeMin(1, 3) (inclusive)', () => [seg.rangeSum(1, 3), seg.rangeMin(1, 3)]);
  seg.update(3, 10);
  console.log(`update(3, 10) -> ${show(seg.toList())}`);
  run('rangeSum(1, 3), rangeMin(1, 3) after the update', () => [seg.rangeSum(1, 3), seg.rangeMin(1, 3)]);
  run('edge case: rangeSum(4, 4) (one element)', () => seg.rangeSum(4, 4));
  run('rangeSum(3, 1) (l > r)', () => seg.rangeSum(3, 1));
  run('rangeSum(0, 0) on an empty tree', () => new SegmentTree([]).rangeSum(0, 0));

  console.log('== Fenwick tree (binary indexed tree) ==');
  const fen = new FenwickTree(values);
  // prefixSum walks i -= i & -i: one step per set bit of the index.
  run('prefixSum(3), rangeSum(2, 4)', () => [fen.prefixSum(3), fen.rangeSum(2, 4)]);
  // add() changes by a delta; update() sets a value (it adds the difference).
  fen.add(0, 10);
  fen.update(5, 0);
  console.log(`add(0, 10), update(5, 0) -> ${show(fen.toList())}`);
  run('rangeSum(0, 5)', () => fen.rangeSum(0, 5));
  run('add(1, 0.5) (non-integer delta)', () => fen.add(1, 0.5));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
