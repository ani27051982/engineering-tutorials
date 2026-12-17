/**
 * Bubble sort.
 *
 * @module algorithms/sorting/bubblesort/bubble-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Bubble sort: sweep left to right swapping adjacent out-of-order neighbours,
 * so the largest remaining element "bubbles" to the end of each pass.
 *
 * Invariant: after pass p the p largest elements sit in their final places, so
 * each pass stops one position earlier. A pass with no swap proves the array is
 * sorted and ends the sort early, which is what makes the best case O(n).
 * Swapping only on a STRICT `compare > 0` leaves equal neighbours in place: stable.
 *
 * Time O(n^2) worst/average, O(n) best (one pass over sorted input).
 * Space O(1) beyond the copy. Stable. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function bubbleSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  for (let end = a.length - 1; end > 0; end -= 1) {
    let swapped = false;
    for (let i = 0; i < end; i += 1) {
      if (compare(a[i], a[i + 1]) > 0) {
        [a[i], a[i + 1]] = [a[i + 1], a[i]];
        swapped = true;
      }
    }
    if (!swapped) break; // nothing moved: every neighbour pair is in order
  }
  return a;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link bubbleSort}: a small unsorted array, the untouched input, a custom
 * comparator, stability on equal keys, the early exit on sorted input and the edge cases.
 *
 * Run from `dsa/nodejs`: `node algorithms/sorting/bubblesort/bubble-sort.js`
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

  console.log('== Bubble sort ==');
  const input = [5, 1, 4, 2, 8];
  run(`bubbleSort(${show(input)})`, () => bubbleSort(input));
  // The lesson copies first, so the caller's array is unchanged.
  console.log(`input afterwards -> ${show(input)} (not mutated)`);
  run('descending comparator (a, b) => b - a', () => bubbleSort(input, (a, b) => b - a));
  // Stable: equal keys keep their input order ('b' was before 'a', and still is).
  const pairs = [[1, 'b'], [0, 'x'], [1, 'a']];
  run(`sort ${show(pairs)} by first item (stable)`, () => bubbleSort(pairs, (p, q) => p[0] - q[0]));
  run('already sorted [1, 2, 3, 4] (one pass, no swap, early exit)', () => bubbleSort([1, 2, 3, 4]));
  run('edge case: empty array', () => bubbleSort([]));
  // There is no error path: every array is valid input, including [] and one element.
  run('edge case: one element [7]', () => bubbleSort([7]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
