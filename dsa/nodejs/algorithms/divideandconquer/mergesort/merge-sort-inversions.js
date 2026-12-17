/**
 * Merge sort that also counts inversions: the "divide and conquer" framing of merge sort.
 *
 * @module algorithms/divideandconquer/mergesort/merge-sort-inversions
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @typedef {object} InversionCount
 * @property {number[]} sorted the input in ascending order (a new array)
 * @property {number} inversions number of pairs `i < j` with `items[i] > items[j]`
 */

/**
 * Sorts `items` and counts its inversions: pairs `i < j` with `items[i] > items[j]`
 * (equal values are NOT an inversion). The count measures how far from sorted the input is:
 * 0 when sorted, n(n-1)/2 when strictly decreasing.
 *
 * Divide: split in half. Conquer: sort and count each half recursively. Combine: merge, and
 * whenever the next value comes from the RIGHT half, it is smaller than every value still waiting
 * in the left half, so add `left.length - i` (all of them, in one step). On a tie take from the
 * LEFT half first, so equal values are never counted.
 *
 * Time O(n log n), space O(n) extra; recursion depth O(log n). Does not mutate `items`.
 * @param {readonly number[]} items
 * @returns {InversionCount}
 */
export function mergeSortCountInversions(items) {
  /**
   * @param {number[]} a
   * @returns {[number[], number]}
   */
  const sortCount = (a) => {
    if (a.length <= 1) return [a, 0];
    const mid = a.length >> 1;
    const [left, leftCount] = sortCount(a.slice(0, mid));
    const [right, rightCount] = sortCount(a.slice(mid));
    /** @type {number[]} */
    const merged = [];
    let inversions = leftCount + rightCount;
    let i = 0;
    let j = 0;
    while (i < left.length && j < right.length) {
      if (left[i] <= right[j]) { // `<=`: ties come from the left, so equal pairs are not counted
        merged.push(left[i]);
        i += 1;
      } else {
        merged.push(right[j]);
        inversions += left.length - i; // right[j] is smaller than every remaining left value
        j += 1;
      }
    }
    while (i < left.length) merged.push(left[i++]);
    while (j < right.length) merged.push(right[j++]);
    return [merged, inversions];
  };
  const [sorted, inversions] = sortCount([...items]);
  return { sorted, inversions };
}
