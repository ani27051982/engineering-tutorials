/**
 * Power-of-two test with a single bit trick.
 *
 * @module algorithms/bitmanipulation/poweroftwo/power-of-two
 *
 * @author Animesh Kumar Dubey
 */

/**
 * True when `n` is a power of two (1, 2, 4, 8, ...): it is positive and has exactly one set bit.
 * Clearing the lowest set bit with `n & (n - 1)` leaves 0 exactly in that case.
 *
 * `n > 0` is checked first: 0 also satisfies `n & (n - 1) === 0`, and negative numbers are never
 * powers of two (−2^31 even has a single set bit in two's complement). The parentheses matter:
 * `n & n - 1 === 0` parses as `n & ((n - 1) === 0)` in JavaScript.
 *
 * Time O(1), space O(1).
 * @param {number} n integer in `[-2^31, 2^31 - 1]`
 * @returns {boolean}
 */
export function isPowerOfTwo(n) {
  return n > 0 && (n & (n - 1)) === 0;
}
