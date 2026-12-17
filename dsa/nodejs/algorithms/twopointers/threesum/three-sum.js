/**
 * Three sum: all distinct value triplets with a given sum, by sorting plus two pointers.
 *
 * @module algorithms/twopointers/threesum/three-sum
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Every distinct triplet of VALUES `[a, b, c]` taken from three different positions of `nums`
 * with `a + b + c === target`. Each triplet is ascending (`a <= b <= c`), the list is sorted
 * lexicographically, and no triplet appears twice.
 *
 * Sort a copy. Fix the smallest value `a[i]` (skipping a value equal to the previous one, which
 * would repeat its triplets), then run the opposite-ends pair search on `a[i+1..n-1]` for
 * `target - a[i]`: too small → `lo += 1`, too big → `hi -= 1`. After a hit, move `lo` past every
 * copy of its value (so the same `[a, b, c]` is not found again) and step `hi` in.
 * Fixing `i` in increasing order and moving `lo` upward emits the triplets already sorted.
 *
 * Time O(n^2) (n pair searches of O(n) each, after an O(n log n) sort), space O(n) for the copy.
 * Does not mutate `nums`.
 * @param {readonly number[]} nums
 * @param {number} target
 * @returns {number[][]} `[]` when there are fewer than 3 numbers or no triplet matches
 */
export function threeSum(nums, target) {
  const a = [...nums].sort((x, y) => x - y);
  /** @type {number[][]} */
  const out = [];
  for (let i = 0; i < a.length - 2; i += 1) {
    if (i > 0 && a[i] === a[i - 1]) continue; // same first value → same triplets as before
    let lo = i + 1;
    let hi = a.length - 1;
    while (lo < hi) {
      const sum = a[i] + a[lo] + a[hi];
      if (sum < target) {
        lo += 1;
      } else if (sum > target) {
        hi -= 1;
      } else {
        out.push([a[i], a[lo], a[hi]]);
        lo += 1;
        while (lo < hi && a[lo] === a[lo - 1]) lo += 1; // skip duplicate middle values
        hi -= 1;
      }
    }
  }
  return out;
}
