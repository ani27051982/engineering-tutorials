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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link heapSort}: a small unsorted array, the untouched input, a custom
 * comparator, duplicates and the edge cases.
 *
 * Run from `dsa/nodejs`: `node algorithms/sorting/heapsort/heap-sort.js`
 *
 * @returns {void}
 */
function main() {
  /** @param {unknown} v @returns {string} one-line, readable form of a demo value */
  const show = (v) =>
    Array.isArray(v)
      ? `[${v.map(show).join(', ')}]`
      : v !== null && typeof v === 'object'
        ? `{ ${Object.entries(v).map(([k, x]) => `${k}: ${show(x)}`).join(', ')} }`
        : typeof v === 'number' ? String(v) : (JSON.stringify(v) ?? String(v));
  /**
   * Prints `label -> result`, or `label -> error: <name>: <message>` when the call throws,
   * so the demo can show error paths without stopping.
   * @param {string} label
   * @param {() => unknown} fn
   */
  const run = (label, fn) => {
    try {
      console.log(`${label} -> ${show(fn())}`);
    } catch (err) {
      console.log(`${label} -> error: ${err instanceof Error ? `${err.name}: ${err.message}` : String(err)}`);
    }
  };

  console.log('== Heap sort ==');
  const input = [12, 11, 13, 5, 6, 7];
  run(`heapSort(${show(input)})`, () => heapSort(input));
  console.log(`input afterwards -> ${show(input)} (not mutated)`);
  // A max-heap built with the comparator puts the "largest" last, so (a, b) => b - a sorts descending.
  run('descending comparator (a, b) => b - a', () => heapSort(input, (a, b) => b - a));
  run('duplicates [3, 1, 2, 3, 1]', () => heapSort([3, 1, 2, 3, 1]));
  run('edge case: empty array', () => heapSort([]));
  // There is no error path: every array is valid input.
  run('edge case: one element [9]', () => heapSort([9]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
