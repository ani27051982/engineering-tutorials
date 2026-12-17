/**
 * Jump search on a sorted array.
 *
 * @module algorithms/searching/jumpsearch/jump-search
 *
 * @author Animesh Kumar Dubey
 */
import { integerSqrt } from '../binarysearchonanswer/integer-sqrt.js';

/**
 * Jump search: hop forward in blocks of `floor(sqrt(n))`, then scan one block.
 *
 * We keep jumping while the LAST element of the current block, `sorted[end-1]`,
 * is `< target`: every element of that block is then `< target`, so the
 * leftmost copy cannot be in it. The first block whose last element is
 * `>= target` is the only one that can hold the leftmost copy; scan it left to
 * right and stop early at the first element greater than the target.
 * A block size of sqrt(n) balances the two phases (n/step jumps + step scans).
 * The block size uses integer square root, not `Math.sqrt`, so it is exact for
 * any length.
 *
 * Time O(sqrt n), space O(1).
 * @param {readonly number[]} sorted ascending array (duplicates allowed)
 * @param {number} target
 * @returns {number} LEFTMOST index of `target`, or -1
 */
export function jumpSearch(sorted, target) {
  const n = sorted.length;
  if (n === 0) return -1;
  const step = integerSqrt(n); // >= 1 because n >= 1
  let prev = 0;
  let end = step;
  while (end < n && sorted[end - 1] < target) {
    prev = end;
    end += step;
  }
  for (let i = prev; i < Math.min(end, n); i += 1) {
    if (sorted[i] === target) return i;
    if (sorted[i] > target) return -1;
  }
  return -1;
}
