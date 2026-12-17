/**
 * Pair sum on a sorted array, with pointers moving in from both ends.
 *
 * @module algorithms/twopointers/pairsum/pair-sum
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Finds indices `[i, j]` (i < j) of a sorted array whose values add up to `target`.
 * If the sum is too small, only moving `i` right can increase it; if too large,
 * only moving `j` left can decrease it. So no pair is ever skipped.
 * Time O(n), space O(1).
 * @param {readonly number[]} sorted ascending array
 * @param {number} target
 * @returns {number[]} `[i, j]`, or `[]` if no pair exists
 */
export function pairSum(sorted, target) {
  let i = 0;
  let j = sorted.length - 1;
  // `i < j` (not `<=`): an element must not pair with itself.
  while (i < j) {
    const sum = sorted[i] + sorted[j];
    if (sum === target) return [i, j];
    if (sum < target) i += 1;
    else j -= 1;
  }
  return [];
}
