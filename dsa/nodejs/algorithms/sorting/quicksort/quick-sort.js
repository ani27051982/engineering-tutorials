/**
 * Quick sort with a median-of-three pivot and a three-way partition.
 *
 * @module algorithms/sorting/quicksort/quick-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Quick sort with a median-of-three pivot and a three-way partition.
 *
 * Time O(n log n) average, O(n^2) worst (very unlikely with median-of-three).
 * Space O(log n) extra: we recurse only into the SMALLER part and loop over the
 * larger one, so the call depth never exceeds log2(n) even in the worst case.
 * Not stable. The input is never mutated (we sort a copy).
 *
 * Two guards against well-known failures:
 * - median-of-three: a "first element" pivot is O(n^2) and recurses n deep on
 *   sorted input (10 000 sorted numbers would overflow the stack);
 * - three-way partition (< pivot, == pivot, > pivot): with many duplicates a
 *   two-way partition degrades to O(n^2); here all equal keys are done at once.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link quickSort}: a small unsorted array, the untouched input, a custom
 * comparator, the inputs that break naive quick sorts (sorted, all equal) and the edge cases.
 *
 * Run from `dsa/nodejs`: `node algorithms/sorting/quicksort/quick-sort.js`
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

  console.log('== Quick sort ==');
  const input = [10, 7, 8, 9, 1, 5];
  run(`quickSort(${show(input)})`, () => quickSort(input));
  console.log(`input afterwards -> ${show(input)} (not mutated)`);
  run('descending comparator (a, b) => b - a', () => quickSort(input, (a, b) => b - a));
  // Already sorted input is the classic worst case for a first/last-element pivot; the
  // lesson's median-of-three pivot and smaller-side recursion keep it fast and shallow.
  const sorted = Array.from({ length: 20_000 }, (_, i) => i);
  run('20,000 already sorted numbers: first five', () => quickSort(sorted).slice(0, 5));
  // Many duplicates: the three-way partition (< pivot, == pivot, > pivot) settles them at once.
  run('all equal [4, 4, 4, 4]', () => quickSort([4, 4, 4, 4]));
  run('edge case: empty array', () => quickSort([]));
  // There is no error path: every array is valid input.
  run('edge case: one element [3]', () => quickSort([3]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
