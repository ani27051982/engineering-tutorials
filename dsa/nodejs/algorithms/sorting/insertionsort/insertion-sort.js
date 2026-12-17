/**
 * Insertion sort.
 *
 * @module algorithms/sorting/insertionsort/insertion-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Insertion sort: grow a sorted prefix one element at a time.
 *
 * Time O(n^2) worst/average, O(n) on already-sorted input. Space O(n) for the copy.
 * Stable. Excellent for tiny or nearly-sorted arrays. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function insertionSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  // Invariant: a[0..i-1] is sorted at the start of every outer iteration.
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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link insertionSort}: a small unsorted array, the untouched input, a custom
 * comparator, stability, the fast nearly-sorted case and the edge cases.
 *
 * Run from `dsa/nodejs`: `node algorithms/sorting/insertionsort/insertion-sort.js`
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

  console.log('== Insertion sort ==');
  const input = [12, 11, 13, 5, 6];
  run(`insertionSort(${show(input)})`, () => insertionSort(input));
  console.log(`input afterwards -> ${show(input)} (not mutated)`);
  run('descending comparator (a, b) => b - a', () => insertionSort(input, (a, b) => b - a));
  const pairs = [[1, 'b'], [0, 'x'], [1, 'a']];
  run(`sort ${show(pairs)} by first item (stable)`, () => insertionSort(pairs, (p, q) => p[0] - q[0]));
  // Nearly sorted input is the sweet spot: each element shifts only a step or two.
  run('nearly sorted [1, 2, 4, 3, 5, 6]', () => insertionSort([1, 2, 4, 3, 5, 6]));
  run('edge case: empty array', () => insertionSort([]));
  // There is no error path: every array is valid input.
  run('edge case: one element [42]', () => insertionSort([42]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
