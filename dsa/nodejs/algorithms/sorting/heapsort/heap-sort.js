/**
 * Heap sort.
 *
 * @module algorithms/sorting/heapsort/heap-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Heap sort: build a max-heap in place, then repeatedly move the max to the end.
 *
 * Time O(n log n) in every case. Space O(1) beyond the copy. Not stable.
 * Useful when a guaranteed O(n log n) with no extra memory matters.
 * The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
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
 * @param {unknown[]} a
 * @param {number} i
 * @param {number} j
 */
function swap(a, i, j) {
  const tmp = a[i];
  a[i] = a[j];
  a[j] = tmp;
}
