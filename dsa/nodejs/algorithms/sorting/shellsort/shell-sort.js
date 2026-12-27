/**
 * Shell sort.
 *
 * @module algorithms/sorting/shellsort/shell-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Shell sort: insertion sort over elements `gap` apart, for shrinking gaps.
 *
 * Gap sequence: Shell's original `n/2, n/4, ..., 1` (integer halving). Large
 * gaps move far-away elements a long way in one step; by the time the gap is 1
 * the array is nearly sorted, and that last pass is a plain insertion sort,
 * which is what guarantees a correct result whatever happened before.
 * Better sequences (Knuth 1, 4, 13, 40, …; Ciura) give the same output faster.
 * The gapped moves jump elements over equal ones, so it is NOT stable.
 *
 * Time O(n^2) worst with Shell's gaps (around O(n^1.5) on random data).
 * Space O(1) beyond the copy. Not stable. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function shellSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  for (let gap = a.length >> 1; gap > 0; gap >>= 1) {
    // Invariant: every "gap-chain" a[i], a[i+gap], a[i+2gap], ... left of `i` is sorted.
    for (let i = gap; i < a.length; i += 1) {
      const value = a[i];
      let j = i;
      while (j >= gap && compare(a[j - gap], value) > 0) {
        a[j] = a[j - gap];
        j -= gap;
      }
      a[j] = value;
    }
  }
  return a;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link shellSort}: a small unsorted array, the untouched input, a custom
 * comparator, a reverse-sorted input and the edge cases.
 *
 * Run from `dsa/nodejs`: `node algorithms/sorting/shellsort/shell-sort.js`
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

  console.log('== Shell sort ==');
  const input = [23, 12, 1, 8, 34, 54, 2, 3];
  run(`shellSort(${show(input)})`, () => shellSort(input));
  console.log(`input afterwards -> ${show(input)} (not mutated)`);
  run('descending comparator (a, b) => b - a', () => shellSort(input, (a, b) => b - a));
  // Large gaps move far-away elements in few steps; the final gap-1 pass is an insertion sort
  // on an almost sorted array.
  run('reverse sorted [9, 8, 7, 6, 5, 4, 3, 2, 1]', () => shellSort([9, 8, 7, 6, 5, 4, 3, 2, 1]));
  run('edge case: empty array', () => shellSort([]));
  // There is no error path: every array is valid input.
  run('edge case: one element [1]', () => shellSort([1]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
