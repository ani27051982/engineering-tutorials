/**
 * Five classic sorting algorithms.
 *
 * Contract shared by every function here: the input array is NEVER mutated;
 * a new sorted array is returned. Callers can therefore sort data they do not
 * own (for example a frozen array or a list another module still uses).
 *
 * The comparison-based sorts take an optional comparator with the same contract
 * as `Array.prototype.sort` (negative / zero / positive). The default compares
 * numbers numerically; note that JavaScript's built-in `sort()` without a
 * comparator compares as STRINGS (`[10, 9].sort()` gives `[10, 9]`).
 *
 * @module algorithms/sorting/sorting
 */

/**
 * @template T
 * @callback Comparator
 * @param {T} a
 * @param {T} b
 * @returns {number} negative if a < b, 0 if equal, positive if a > b
 */

/**
 * Numeric ascending order.
 * @param {number} a
 * @param {number} b
 * @returns {number}
 */
export const ascending = (a, b) => a - b;

/**
 * Insertion sort: grow a sorted prefix one element at a time.
 *
 * Time O(n^2) worst/average, O(n) on already-sorted input. Space O(n) for the copy.
 * Stable. Excellent for tiny or nearly-sorted arrays.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare]
 * @returns {T[]} new sorted array
 */
export function insertionSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  for (let i = 1; i < a.length; i += 1) {
    const value = a[i];
    let j = i - 1;
    // Shift larger elements right; `> 0` (not `>= 0`) keeps equal elements in order (stability).
    while (j >= 0 && compare(a[j], value) > 0) {
      a[j + 1] = a[j];
      j -= 1;
    }
    a[j + 1] = value;
  }
  return a;
}

/**
 * Merge sort: split in halves, sort each, merge.
 *
 * Time O(n log n) in every case. Space O(n). Stable.
 * Recursion depth is only log2(n), so it is safe for large inputs.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare]
 * @returns {T[]} new sorted array
 */
export function mergeSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  if (input.length <= 1) return [...input];
  const middle = Math.floor(input.length / 2);
  const left = mergeSort(input.slice(0, middle), compare);
  const right = mergeSort(input.slice(middle), compare);

  const merged = [];
  let i = 0;
  let j = 0;
  while (i < left.length && j < right.length) {
    // `<= 0` takes from the left on ties, which is what makes merge sort stable.
    if (compare(left[i], right[j]) <= 0) {
      merged.push(left[i]);
      i += 1;
    } else {
      merged.push(right[j]);
      j += 1;
    }
  }
  while (i < left.length) merged.push(left[i++]);
  while (j < right.length) merged.push(right[j++]);
  return merged;
}

/**
 * Quick sort with a median-of-three pivot and a three-way partition.
 *
 * Time O(n log n) average, O(n^2) worst (very unlikely with median-of-three).
 * Space O(log n) extra: we recurse only into the SMALLER part and loop over the
 * larger one, so the call depth never exceeds log2(n) even in the worst case.
 * Not stable.
 *
 * Two guards against well-known failures:
 * - median-of-three: a "first element" pivot is O(n^2) and recurses n deep on
 *   sorted input (10 000 sorted numbers would overflow the stack);
 * - three-way partition (< pivot, == pivot, > pivot): with many duplicates a
 *   two-way partition degrades to O(n^2); here all equal keys are done at once.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare]
 * @returns {T[]} new sorted array
 */
export function quickSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  quickSortRange(a, 0, a.length - 1, compare);
  return a;
}

/**
 * Sorts `a[lo..hi]` (inclusive) in place.
 * @template T
 * @param {T[]} a
 * @param {number} lo
 * @param {number} hi
 * @param {Comparator<T>} compare
 */
function quickSortRange(a, lo, hi, compare) {
  while (lo < hi) {
    const pivot = medianOfThree(a[lo], a[lo + ((hi - lo) >> 1)], a[hi], compare);

    // Dutch national flag partition. Invariant during the loop:
    //   a[lo..lt-1] < pivot, a[lt..i-1] == pivot, a[gt+1..hi] > pivot, a[i..gt] unknown.
    let lt = lo;
    let i = lo;
    let gt = hi;
    while (i <= gt) {
      const order = compare(a[i], pivot);
      if (order < 0) {
        swap(a, lt, i);
        lt += 1;
        i += 1;
      } else if (order > 0) {
        swap(a, i, gt);
        gt -= 1;
      } else {
        i += 1;
      }
    }

    // Recurse into the smaller side, iterate on the larger one (tail-call elimination by hand).
    if (lt - lo < hi - gt) {
      quickSortRange(a, lo, lt - 1, compare);
      lo = gt + 1;
    } else {
      quickSortRange(a, gt + 1, hi, compare);
      hi = lt - 1;
    }
  }
}

/**
 * Middle value of three according to `compare`.
 * @template T
 * @param {T} x
 * @param {T} y
 * @param {T} z
 * @param {Comparator<T>} compare
 * @returns {T}
 */
function medianOfThree(x, y, z, compare) {
  if (compare(x, y) > 0) [x, y] = [y, x];
  if (compare(y, z) > 0) [y, z] = [z, y];
  if (compare(x, y) > 0) [x, y] = [y, x];
  return y;
}

/**
 * @param {unknown[]} a
 * @param {number} i
 * @param {number} j
 */
function swap(a, i, j) {
  const tmp = a[i];
  a[i] = a[j];
  a[j] = tmp;
}

/**
 * Heap sort: build a max-heap in place, then repeatedly move the max to the end.
 *
 * Time O(n log n) in every case. Space O(1) beyond the copy. Not stable.
 * Useful when a guaranteed O(n log n) with no extra memory matters.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare]
 * @returns {T[]} new sorted array
 */
export function heapSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  // Heapify: sift down every internal node, last one first. This is O(n), not O(n log n).
  for (let i = (a.length >> 1) - 1; i >= 0; i -= 1) siftDown(a, i, a.length, compare);
  // Invariant: a[0..end-1] is a max-heap and a[end..] holds the largest values, sorted.
  for (let end = a.length - 1; end > 0; end -= 1) {
    swap(a, 0, end);
    siftDown(a, 0, end, compare);
  }
  return a;
}

/**
 * Restores the max-heap property for the subtree rooted at `i` within `a[0..size-1]`.
 * @template T
 * @param {T[]} a
 * @param {number} i
 * @param {number} size
 * @param {Comparator<T>} compare
 */
function siftDown(a, i, size, compare) {
  for (;;) {
    const left = 2 * i + 1;
    const right = left + 1;
    let largest = i;
    if (left < size && compare(a[left], a[largest]) > 0) largest = left;
    if (right < size && compare(a[right], a[largest]) > 0) largest = right;
    if (largest === i) return;
    swap(a, i, largest);
    i = largest;
  }
}

/**
 * Counting sort for integers: count each value, then emit them in order.
 *
 * Time O(n + k) and space O(k) where k = max - min + 1. Not comparison based,
 * so it beats the O(n log n) lower bound, but only when k is small.
 *
 * @param {readonly number[]} input integers
 * @returns {number[]} new sorted array
 * @throws {TypeError} if an element is not an integer
 */
export function countingSort(input) {
  if (input.length === 0) return [];
  for (const x of input) {
    if (!Number.isInteger(x)) throw new TypeError(`countingSort needs integers, got ${x}`);
  }
  // Shift by `min` so negative numbers map to valid array indices.
  const min = Math.min(...input);
  const max = Math.max(...input);
  const counts = new Array(max - min + 1).fill(0);
  for (const x of input) counts[x - min] += 1;

  const out = [];
  for (let offset = 0; offset < counts.length; offset += 1) {
    for (let c = 0; c < counts[offset]; c += 1) out.push(offset + min);
  }
  return out;
}
