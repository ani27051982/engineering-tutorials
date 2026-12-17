/**
 * Count the 1 bits of an integer with Brian Kernighan's trick.
 *
 * @module algorithms/bitmanipulation/countsetbits/count-set-bits
 *
 * @author Animesh Kumar Dubey
 */

/** Exclusive upper bound of the accepted range: JavaScript bitwise operators work on 32-bit signed integers. */
const LIMIT = 2 ** 31;

/**
 * Number of set bits (the population count) of `n`.
 *
 * `n & (n - 1)` clears the LOWEST set bit: subtracting 1 flips that bit to 0 and every 0 below it
 * to 1, and the AND keeps only the bits above. So the loop runs once per set bit, not once per bit.
 *
 * The range is checked first: JavaScript's `&` converts to a 32-bit signed integer, so 2^31 and
 * beyond would silently wrap, and a negative input (two's complement, a run of leading ones) is
 * outside the lesson's contract.
 *
 * Time O(number of set bits) <= O(31), space O(1).
 * @param {number} n integer with `0 <= n < 2^31`
 * @returns {number}
 * @throws {RangeError} if `n` is not an integer in `[0, 2^31)`
 */
export function countSetBits(n) {
  if (!Number.isInteger(n) || n < 0 || n >= LIMIT) throw new RangeError(`n must be an integer in [0, 2^31), got ${n}`);
  let count = 0;
  let rest = n;
  while (rest !== 0) {
    rest &= rest - 1; // drop the lowest set bit
    count += 1;
  }
  return count;
}
