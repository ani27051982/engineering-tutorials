/**
 * Index and range checks shared by the segment tree and the Fenwick tree, so
 * both reject exactly the same queries. Not re-exported from the topic barrel.
 *
 * @module datastructures/rangequery/range-checks
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @param {number} i
 * @param {number} n number of elements
 * @throws {RangeError} unless `0 <= i < n`
 */
export function checkRangeIndex(i, n) {
  if (!Number.isInteger(i) || i < 0 || i >= n) throw new RangeError(`index ${i} out of range [0, ${n})`);
}

/**
 * Ranges are INCLUSIVE `[l, r]`, 0-based. On an empty array every range is bad.
 * @param {number} l
 * @param {number} r
 * @param {number} n number of elements
 * @throws {RangeError} if `l > r`, `l < 0` or `r >= n`
 */
export function checkInclusiveRange(l, r, n) {
  if (!Number.isInteger(l) || !Number.isInteger(r) || l < 0 || r >= n || l > r) {
    throw new RangeError(`bad range [${l}, ${r}] for ${n} elements`);
  }
}

/**
 * Copies `values`, checking that every element is a safe integer.
 * @param {Iterable<number>} values
 * @returns {number[]}
 * @throws {RangeError}
 */
export function copyIntegers(values) {
  const copy = [...values];
  for (const v of copy) if (!Number.isSafeInteger(v)) throw new RangeError(`values must be integers, got ${v}`);
  return copy;
}
