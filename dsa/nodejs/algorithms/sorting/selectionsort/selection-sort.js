/**
 * Selection sort.
 *
 * @module algorithms/sorting/selectionsort/selection-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Selection sort: find the minimum of the unsorted suffix and swap it to the
 * front of that suffix.
 *
 * Invariant: at the start of iteration i, `a[0..i-1]` holds the i smallest
 * elements in their final order. Ties keep the FIRST minimum (strict `<`), but
 * the long-distance swap can still jump an element over an equal one, so the
 * sort is NOT stable (`[2a, 2b, 1]` → `[1, 2b, 2a]`).
 * It does at most n - 1 swaps, which matters only when writes are expensive.
 *
 * Time O(n^2) in every case (it never notices sorted input).
 * Space O(1) beyond the copy. Not stable. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function selectionSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  for (let i = 0; i < a.length - 1; i += 1) {
    let smallest = i;
    for (let j = i + 1; j < a.length; j += 1) {
      if (compare(a[j], a[smallest]) < 0) smallest = j;
    }
    if (smallest !== i) [a[i], a[smallest]] = [a[smallest], a[i]];
  }
  return a;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link selectionSort}: a small unsorted array, the untouched input, a custom
 * comparator, the instability on equal keys and the edge cases.
 *
 * Run from `dsa/nodejs`: `node algorithms/sorting/selectionsort/selection-sort.js`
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

  console.log('== Selection sort ==');
  const input = [64, 25, 12, 22, 11];
  run(`selectionSort(${show(input)})`, () => selectionSort(input));
  console.log(`input afterwards -> ${show(input)} (not mutated)`);
  run('descending comparator (a, b) => b - a', () => selectionSort(input, (a, b) => b - a));
  // NOT stable: the long-distance swap of the minimum can jump over an equal key.
  const pairs = [[2, 'a'], [2, 'b'], [1, 'c']];
  run(`sort ${show(pairs)} by first item (unstable: 'b' can end before 'a')`, () =>
    selectionSort(pairs, (p, q) => p[0] - q[0]));
  run('edge case: empty array', () => selectionSort([]));
  // There is no error path: every array is valid input.
  run('edge case: duplicates [3, 1, 3, 1]', () => selectionSort([3, 1, 3, 1]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
