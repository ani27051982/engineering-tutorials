/**
 * Interpolation search on a sorted array.
 *
 * @module algorithms/searching/interpolationsearch/interpolation-search
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Interpolation search: instead of probing the middle, probe where the target
 * SHOULD be if the values grow linearly, like opening a phone book near "S".
 *
 *   pos = lo + floor((target - a[lo]) * (hi - lo) / (a[hi] - a[lo]))
 *
 * Inside the loop `a[lo] <= target <= a[hi]`, so the numerator is >= 0 and
 * `pos` stays in `[lo, hi]`. If `a[lo] === a[hi]` the whole range is one value
 * (equal to the target), so we probe `lo` instead of dividing by zero.
 * After a hit we step LEFT over equal values to return the leftmost copy.
 *
 * The product `(target - a[lo]) * (hi - lo)` can exceed 2^53 for huge values;
 * it is then computed with BigInt so the probe stays exact (typed languages
 * need 64-bit integers here for the same reason).
 *
 * Time O(log log n) expected on uniformly spread values, O(n) worst
 * (e.g. exponentially growing values). Space O(1).
 * @param {readonly number[]} sorted ascending array of integers (duplicates allowed)
 * @param {number} target
 * @returns {number} LEFTMOST index of `target`, or -1
 */
export function interpolationSearch(sorted, target) {
  let lo = 0;
  let hi = sorted.length - 1;
  while (lo <= hi && sorted[lo] <= target && target <= sorted[hi]) {
    const pos = sorted[hi] === sorted[lo] ? lo : probe(sorted, lo, hi, target);
    if (sorted[pos] === target) {
      let first = pos;
      while (first > 0 && sorted[first - 1] === target) first -= 1;
      return first;
    }
    if (sorted[pos] < target) lo = pos + 1;
    else hi = pos - 1;
  }
  return -1;
}

/**
 * The interpolation probe, exact even when the intermediate product is not a safe integer.
 * @param {readonly number[]} sorted
 * @param {number} lo
 * @param {number} hi
 * @param {number} target with `sorted[lo] <= target <= sorted[hi]` and `sorted[lo] < sorted[hi]`
 * @returns {number} index in `[lo, hi]`
 */
function probe(sorted, lo, hi, target) {
  const product = (target - sorted[lo]) * (hi - lo);
  if (Number.isSafeInteger(product)) return lo + Math.floor(product / (sorted[hi] - sorted[lo]));
  const exact = (BigInt(target) - BigInt(sorted[lo])) * BigInt(hi - lo) / (BigInt(sorted[hi]) - BigInt(sorted[lo]));
  return lo + Number(exact); // BigInt division truncates, which is floor for non-negative values
}
