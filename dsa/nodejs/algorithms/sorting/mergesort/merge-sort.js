/**
 * Merge sort and its heart, the two-pointer merge of two sorted arrays.
 *
 * @module algorithms/sorting/mergesort/merge-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Merges two sorted arrays into one new sorted array, with one pointer per input.
 * Ties take from `a` first, which is what makes merge sort stable.
 * Time O(n + m), space O(n + m).
 * @template T
 * @param {readonly T[]} a sorted by `compare`
 * @param {readonly T[]} b sorted by `compare`
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]}
 */
export function mergeSortedArrays(a, b, compare = /** @type {Comparator<T>} */ (ascending)) {
  const out = [];
  let i = 0;
  let j = 0;
  while (i < a.length && j < b.length) {
    // `<= 0` takes from the left on ties: stability.
    if (compare(a[i], b[j]) <= 0) out.push(a[i++]);
    else out.push(b[j++]);
  }
  // At most one of these loops runs: the other input is exhausted.
  while (i < a.length) out.push(a[i++]);
  while (j < b.length) out.push(b[j++]);
  return out;
}

/**
 * Merge sort: split in halves, sort each, merge.
 *
 * Time O(n log n) in every case. Space O(n). Stable.
 * Recursion depth is only log2(n), so it is safe for large inputs.
 * The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function mergeSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  if (input.length <= 1) return [...input];
  const middle = Math.floor(input.length / 2);
  const left = mergeSort(input.slice(0, middle), compare);
  const right = mergeSort(input.slice(middle), compare);
  return mergeSortedArrays(left, right, compare);
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link mergeSort} and {@link mergeSortedArrays}: the merge step on its own,
 * a full sort, the untouched input, stability and the edge cases.
 *
 * Run from `dsa/nodejs`: `node algorithms/sorting/mergesort/merge-sort.js`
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

  console.log('== Merge sort ==');
  // The merge step alone: two sorted halves become one sorted array in O(n).
  run('mergeSortedArrays([1, 4, 9], [2, 3, 10])', () => mergeSortedArrays([1, 4, 9], [2, 3, 10]));
  const input = [38, 27, 43, 3, 9, 82, 10];
  run(`mergeSort(${show(input)})`, () => mergeSort(input));
  console.log(`input afterwards -> ${show(input)} (not mutated)`);
  run('descending comparator (a, b) => b - a', () => mergeSort(input, (a, b) => b - a));
  // Stable because the merge takes from the LEFT half on ties.
  const pairs = [[1, 'b'], [0, 'x'], [1, 'a']];
  run(`sort ${show(pairs)} by first item (stable)`, () => mergeSort(pairs, (p, q) => p[0] - q[0]));
  run('edge case: empty array', () => mergeSort([]));
  // There is no error path: every array is valid input.
  run('edge case: merge with an empty side', () => mergeSortedArrays([], [1, 2]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
