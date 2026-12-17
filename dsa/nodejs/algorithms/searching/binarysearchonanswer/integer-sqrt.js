/**
 * Binary search on the answer, worked example: integer square root.
 *
 * @module algorithms/searching/binarysearchonanswer/integer-sqrt
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Largest k whose square is still a safe integer: floor(sqrt(2^53 - 1)).
 * Capping the search range here keeps every `mid * mid` exact.
 */
const MAX_SAFE_ROOT = 94906265;

/**
 * Floor of the square root of a non-negative integer, by "binary search on the
 * answer": the predicate `k * k <= n` is true for small k and false for large k,
 * and we look for the last k where it holds.
 * Time O(log n), space O(1).
 * @param {number} n non-negative safe integer
 * @returns {number} largest k with k*k <= n
 * @throws {RangeError} if `n` is negative or not a safe integer
 */
export function integerSqrt(n) {
  if (!Number.isSafeInteger(n) || n < 0) throw new RangeError(`integerSqrt needs a non-negative safe integer, got ${n}`);
  // Search the first k in [0, hi) with k*k > n; the answer is k - 1.
  // hi = min(n, MAX_SAFE_ROOT + 1) + 1 keeps every mid*mid below 2^54, where it is
  // still an exact (even) integer.
  let lo = 0;
  let hi = Math.min(n, MAX_SAFE_ROOT + 1) + 1;
  while (lo < hi) {
    const mid = (lo + hi) >>> 1;
    if (mid * mid <= n) lo = mid + 1;
    else hi = mid;
  }
  return lo - 1;
}
