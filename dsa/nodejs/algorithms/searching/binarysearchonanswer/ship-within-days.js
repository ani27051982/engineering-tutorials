/**
 * Binary search on the answer, worked example: capacity to ship packages within D days.
 *
 * @module algorithms/searching/binarysearchonanswer/ship-within-days
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Smallest ship capacity that delivers every package, IN THE GIVEN ORDER,
 * within `days` days; each day the ship carries a contiguous run of packages
 * whose total weight is at most the capacity.
 *
 * Why binary search works: feasibility is MONOTONE in the capacity (a bigger
 * ship never needs more days), so the capacities form
 * `infeasible, …, infeasible, feasible, …, feasible` and we search for the
 * first feasible one. The answer lies in `[max(weights), sum(weights)]`: below
 * the heaviest package nothing works, and the total ships everything in one day.
 * Feasibility of one capacity is a greedy O(n) scan: load packages until the
 * next one would overflow, then start a new day.
 *
 * Time O(n log(sum)), space O(1).
 * @param {readonly number[]} weights positive integers, shipped in this order
 * @param {number} days available days, >= 1
 * @returns {number} minimum capacity
 * @throws {RangeError} if `weights` is empty, a weight is not a positive integer, or `days < 1`
 */
export function shipWithinDays(weights, days) {
  if (weights.length === 0) throw new RangeError('shipWithinDays needs at least one package');
  if (!Number.isInteger(days) || days < 1) throw new RangeError(`days must be an integer >= 1, got ${days}`);
  let lo = 0;
  let hi = 0;
  for (const w of weights) {
    if (!Number.isInteger(w) || w <= 0) throw new RangeError(`weights must be positive integers, got ${w}`);
    lo = Math.max(lo, w);
    hi += w;
  }
  // Invariant: the answer is in [lo, hi]; hi is always feasible.
  while (lo < hi) {
    const mid = Math.floor((lo + hi) / 2);
    if (daysNeeded(weights, mid) <= days) hi = mid;
    else lo = mid + 1;
  }
  return lo;
}

/**
 * Days needed with a given capacity (greedy: fill each day as much as possible).
 * @param {readonly number[]} weights every weight <= capacity
 * @param {number} capacity
 * @returns {number}
 */
function daysNeeded(weights, capacity) {
  let used = 1;
  let load = 0;
  for (const w of weights) {
    if (load + w > capacity) {
      used += 1;
      load = 0;
    }
    load += w;
  }
  return used;
}
