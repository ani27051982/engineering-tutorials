/**
 * Fenwick tree (binary indexed tree): prefix sums and point updates in
 * O(log n) with a single array of n + 1 numbers.
 *
 * The tree is 1-BASED internally. With `lowbit(i) = i & -i` (the value of the
 * lowest set bit of i), cell `tree[i]` holds the sum of the `lowbit(i)`
 * elements ENDING at position i, i.e. `a[i - lowbit(i) + 1 .. i]` (1-based).
 * Examples: `tree[6]` (110b, lowbit 2) holds a[5..6]; `tree[8]` holds a[1..8].
 *
 * - prefix sum up to i: add `tree[i]`, strip the lowest bit (`i -= lowbit(i)`),
 *   repeat until 0. Each step removes one bit: at most log2(n) steps.
 * - add delta at i: add to `tree[i]`, then move to the next cell whose range
 *   also covers i (`i += lowbit(i)`), until past n.
 * - range sum `[l, r]` = prefix(r) - prefix(l - 1).
 *
 * The public API is 0-based and the prefix sum is INCLUSIVE:
 * `prefixSum(i) = a[0] + ... + a[i]`. Translating to 1-based means using
 * position `i + 1`; forgetting the +1 silently drops `a[i]`.
 *
 * Fenwick trees answer "sum-like" queries (anything with an inverse). For range
 * MIN use the segment tree: a minimum cannot be "subtracted" out of a prefix.
 *
 * @module datastructures/rangequery/fenwick-tree
 *
 * @author Animesh Kumar Dubey
 */
import { checkInclusiveRange, checkRangeIndex, copyIntegers } from './range-checks.js';

/**
 * Lowest set bit of `i` as a value (`12 = 1100b -> 4`). Two's complement makes
 * `-i` flip every bit above the lowest 1, so the AND keeps only that bit.
 * @param {number} i positive integer below 2^31
 * @returns {number}
 */
const lowbit = (i) => i & -i;

/**
 * Fenwick tree for prefix and range sums with point updates.
 *
 * | operation                          | time      |
 * |------------------------------------|-----------|
 * | constructor (build)                | O(n)      |
 * | prefixSum / rangeSum               | O(log n)  |
 * | add / update                       | O(log n)  |
 * | get / size                         | O(1)      |
 * | toList                             | O(n)      |
 * | space                              | O(n)      |
 */
export class FenwickTree {
  /** @type {number[]} plain copy of the array (needed by update and get) */
  #values;
  /** @type {number[]} 1-based Fenwick array, index 0 unused */
  #tree;

  /**
   * Builds the tree in O(n): put every value in its own cell, then push each
   * cell's total once into its parent `i + lowbit(i)`. The input is copied.
   * @param {Iterable<number>} [values] integers; may be empty
   * @throws {RangeError} if a value is not an integer
   */
  constructor(values = []) {
    this.#values = copyIntegers(values);
    const n = this.#values.length;
    this.#tree = [0, ...this.#values];
    for (let i = 1; i <= n; i += 1) {
      const parent = i + lowbit(i);
      if (parent <= n) this.#tree[parent] += this.#tree[i];
    }
  }

  /**
   * `a[0] + ... + a[index]`, INCLUSIVE. O(log n).
   * @param {number} index
   * @returns {number}
   * @throws {RangeError} unless `0 <= index < size`
   */
  prefixSum(index) {
    checkRangeIndex(index, this.#values.length);
    return this.#prefix(index + 1);
  }

  /**
   * `a[l] + ... + a[r]` (inclusive) = prefix(r) - prefix(l - 1). O(log n).
   * @param {number} l
   * @param {number} r
   * @returns {number}
   * @throws {RangeError} on a bad range
   */
  rangeSum(l, r) {
    checkInclusiveRange(l, r, this.#values.length);
    return this.#prefix(r + 1) - this.#prefix(l);
  }

  /**
   * `a[index] += delta`. O(log n).
   * @param {number} index
   * @param {number} delta integer
   * @returns {void}
   * @throws {RangeError} on a bad index or a non-integer delta
   */
  add(index, delta) {
    checkRangeIndex(index, this.#values.length);
    if (!Number.isSafeInteger(delta)) throw new RangeError(`delta must be an integer, got ${delta}`);
    this.#values[index] += delta;
    for (let i = index + 1; i <= this.#values.length; i += lowbit(i)) this.#tree[i] += delta;
  }

  /**
   * ASSIGNS `a[index] = value`, done as `add(index, value - a[index])`. That is
   * why the plain values are kept: the tree alone does not know `a[index]`. O(log n).
   * @param {number} index
   * @param {number} value integer
   * @returns {void}
   * @throws {RangeError} on a bad index or a non-integer value
   */
  update(index, value) {
    checkRangeIndex(index, this.#values.length);
    if (!Number.isSafeInteger(value)) throw new RangeError(`value must be an integer, got ${value}`);
    this.add(index, value - this.#values[index]);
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
   * Sum of the first `count` elements (1-based prefix; `count = 0` gives 0). O(log n).
   * @param {number} count
   * @returns {number}
   */
  #prefix(count) {
    let total = 0;
    for (let i = count; i > 0; i -= lowbit(i)) total += this.#tree[i];
    return total;
  }
}
