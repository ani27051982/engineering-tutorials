/**
 * Binary search on the answer, worked example: Koko eating bananas.
 *
 * @module algorithms/searching/binarysearchonanswer/min-eating-speed
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Minimum integer eating speed `k >= 1` (bananas per hour) that finishes every
 * pile within `h` hours. Each hour Koko eats from ONE pile: a pile of `p`
 * bananas takes `ceil(p / k)` hours.
 *
 * Hours needed only fall as k grows (monotone predicate), and the answer is in
 * `[1, max(piles)]`: at speed max(piles) every pile takes exactly one hour.
 * Binary-search the first k with `sum(ceil(p / k)) <= h`.
 * `ceil(p / k)` is computed in integers as `floor((p + k - 1) / k)`; a
 * floating `Math.ceil(p / k)` can be off by one for huge piles in languages
 * with 32-bit floats or lossy conversions, and integer arithmetic says exactly
 * what we mean.
 *
 * Time O(n log(max pile)), space O(1).
 * @param {readonly number[]} piles positive integers
 * @param {number} h hours available, at least `piles.length`
 * @returns {number} minimum speed
 * @throws {RangeError} if `piles` is empty, a pile is not a positive integer,
 *   or `h < piles.length` (each pile needs at least one hour, so no speed works)
 */
export function minEatingSpeed(piles, h) {
  if (piles.length === 0) throw new RangeError('minEatingSpeed needs at least one pile');
  let hi = 0;
  for (const p of piles) {
    if (!Number.isInteger(p) || p <= 0) throw new RangeError(`piles must be positive integers, got ${p}`);
    hi = Math.max(hi, p);
  }
  if (!Number.isInteger(h) || h < piles.length) {
    throw new RangeError(`h must be an integer >= ${piles.length} (one hour per pile), got ${h}`);
  }
  let lo = 1;
  // Invariant: the answer is in [lo, hi]; hi is always fast enough.
  while (lo < hi) {
    const mid = Math.floor((lo + hi) / 2);
    if (hoursNeeded(piles, mid) <= h) hi = mid;
    else lo = mid + 1;
  }
  return lo;
}

/**
 * Hours to eat every pile at speed `k`.
 * @param {readonly number[]} piles
 * @param {number} k speed, >= 1
 * @returns {number}
 */
function hoursNeeded(piles, k) {
  let hours = 0;
  for (const p of piles) hours += Math.floor((p + k - 1) / k);
  return hours;
}
