/**
 * 0/1 knapsack, bottom-up dynamic programming with a one-dimensional table.
 *
 * @module algorithms/dynamicprogramming/knapsack/knapsack
 *
 * @author Animesh Kumar Dubey
 */

/**
 * 0/1 knapsack: maximum total value with total weight <= capacity, each item used at most once.
 * One-dimensional table `best[c]`; capacities are scanned from HIGH to LOW so that
 * `best[c - w]` still refers to the previous item row (scanning upward would let an
 * item be taken twice, which solves the *unbounded* knapsack instead).
 * Time O(n * capacity), space O(capacity).
 * @param {readonly number[]} weights non-negative integers
 * @param {readonly number[]} values same length as `weights`
 * @param {number} capacity non-negative integer
 * @returns {number}
 * @throws {RangeError} if the arrays differ in length or capacity/weights are invalid
 */
export function knapsack(weights, values, capacity) {
  if (weights.length !== values.length) throw new RangeError('weights and values must have the same length');
  if (!Number.isInteger(capacity) || capacity < 0) throw new RangeError(`capacity must be a non-negative integer, got ${capacity}`);
  const best = new Array(capacity + 1).fill(0);
  weights.forEach((w, item) => {
    if (!Number.isInteger(w) || w < 0) throw new RangeError(`weights must be non-negative integers, got ${w}`);
    for (let c = capacity; c >= w; c -= 1) {
      best[c] = Math.max(best[c], best[c - w] + values[item]);
    }
  });
  return best[capacity];
}
