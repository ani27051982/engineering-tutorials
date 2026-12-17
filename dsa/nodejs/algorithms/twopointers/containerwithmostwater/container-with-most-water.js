/**
 * Container with most water: pointers from both ends, always move the shorter wall.
 *
 * @module algorithms/twopointers/containerwithmostwater/container-with-most-water
 *
 * @author Animesh Kumar Dubey
 */

/**
 * "Container with most water": max of `(j - i) * min(h[i], h[j])`.
 * Start with the widest container; the shorter wall limits the area, so moving
 * the TALLER wall inward can never help. Always move the shorter one.
 * Time O(n), space O(1).
 * @param {readonly number[]} heights non-negative numbers
 * @returns {number} 0 when fewer than two walls
 */
export function maxArea(heights) {
  let i = 0;
  let j = heights.length - 1;
  let best = 0;
  while (i < j) {
    best = Math.max(best, (j - i) * Math.min(heights[i], heights[j]));
    if (heights[i] < heights[j]) i += 1;
    else j -= 1;
  }
  return best;
}
