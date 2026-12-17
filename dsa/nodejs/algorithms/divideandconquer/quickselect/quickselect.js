/**
 * Quickselect: the k-th smallest value by partitioning, recursing into one side only.
 *
 * @module algorithms/divideandconquer/quickselect/quickselect
 *
 * @author Animesh Kumar Dubey
 */

/**
 * The `k`-th smallest value of `items`, with **k 1-based** (k = 1 is the minimum, k = n the
 * maximum). Duplicates count separately, so the answer always equals `sorted(items)[k - 1]`.
 *
 * Works on a copy with an iterative loop. Each round Lomuto-partitions `a[lo..hi]` around the
 * pivot `a[hi]` (last element): values `< pivot` move left, the pivot lands at index `store`, its
 * final sorted position. If `store` is the target index we are done; otherwise continue in the one
 * side that contains the target, discarding the other side entirely.
 *
 * Invariant: the target index `k - 1` is always inside `[lo, hi]`, and every value left of `lo`
 * (right of `hi`) is <= (>=) every value inside.
 *
 * Time O(n) on average, O(n^2) worst case (e.g. sorted input with this last-element pivot; a
 * random pivot makes that unlikely, median-of-medians makes it O(n) guaranteed). Space O(n) for
 * the copy, O(1) besides it. Does not mutate `items`.
 * @param {readonly number[]} items
 * @param {number} k 1-based rank, `1 <= k <= items.length`
 * @returns {number}
 * @throws {RangeError} if `k` is not an integer in `[1, items.length]` (so `[]` always throws)
 */
export function quickselect(items, k) {
  if (!Number.isInteger(k) || k < 1 || k > items.length) {
    throw new RangeError(`k must be an integer in [1, ${items.length}], got ${k}`);
  }
  const a = [...items];
  const target = k - 1;
  let lo = 0;
  let hi = a.length - 1;
  for (;;) {
    const pivot = a[hi];
    let store = lo;
    for (let i = lo; i < hi; i += 1) {
      if (a[i] < pivot) {
        [a[i], a[store]] = [a[store], a[i]];
        store += 1;
      }
    }
    [a[store], a[hi]] = [a[hi], a[store]]; // the pivot is now in its final sorted position
    if (store === target) return a[store];
    if (store < target) lo = store + 1;
    else hi = store - 1;
  }
}
