/**
 * Simplified Timsort: natural runs, binary insertion sort, stack-based merging.
 *
 * @module algorithms/sorting/timsort/tim-sort
 *
 * @author Animesh Kumar Dubey
 */
import { ascending } from '../comparators.js';

/** @template T @typedef {import('../comparators.js').Comparator<T>} Comparator */

/**
 * Minimum run length. CPython and V8 compute a value in 32..64 from n so that
 * n / MIN_RUN is close to a power of two; a fixed 32 keeps the lesson simple
 * and does not change the output.
 */
export const TIM_SORT_MIN_RUN = 32;

/**
 * Timsort (simplified: fixed MIN_RUN, no galloping), the algorithm behind
 * Python's `sorted` and V8's `Array.prototype.sort`.
 *
 * 1. **Find a natural run** starting at `lo`: non-descending
 *    (`a[i] <= a[i+1]`), or STRICTLY descending (`a[i] > a[i+1]`), which is
 *    reversed in place. Only strictly descending runs may be reversed:
 *    reversing `[5a, 5b]` would swap equal keys and break stability.
 * 2. **Extend short runs** to `min(MIN_RUN, remaining)` elements with binary
 *    insertion sort, inserting after equal keys (upper bound) for stability.
 * 3. **Push the run** `{ start, length }` on a stack and merge neighbours while
 *    the stack invariants are violated. With lengths `…, W, Z, Y, X` (X on
 *    top) we want `Z > Y + X`, `W > Z + Y` and `Y > X`: run lengths then grow
 *    at least like Fibonacci numbers, so the stack stays O(log n) deep and
 *    merges stay balanced. Checking `W` too is the 2015 fix found by formal
 *    verification (the original check missed some violations).
 *    At the end, merge whatever remains.
 * Every merge takes from the LEFT run on ties, so the sort is STABLE.
 * Galloping mode (exponential search inside merges) only speeds things up.
 *
 * Time O(n log n) worst, O(n) on already sorted (or reverse sorted) input.
 * Space O(n) for merge buffers. Stable. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input
 * @param {Comparator<T>} [compare] defaults to numeric ascending
 * @returns {T[]} new sorted array
 */
export function timSort(input, compare = /** @type {Comparator<T>} */ (ascending)) {
  const a = [...input];
  const n = a.length;
  /** @type {Array<{ start: number, length: number }>} */
  const runs = [];

  let lo = 0;
  while (lo < n) {
    let hi = naturalRunEnd(a, lo, compare); // a[lo..hi-1] is a non-descending run now
    const forced = Math.min(lo + TIM_SORT_MIN_RUN, n);
    if (hi < forced) {
      binaryInsertionSort(a, lo, forced, hi, compare);
      hi = forced;
    }
    runs.push({ start: lo, length: hi - lo });
    mergeCollapse(a, runs, compare);
    lo = hi;
  }
  // Force collapse: always merge the middle run with its smaller neighbour.
  while (runs.length > 1) {
    let k = runs.length - 2;
    if (k > 0 && runs[k - 1].length < runs[k + 1].length) k -= 1;
    mergeAt(a, runs, k, compare);
  }
  return a;
}

/**
 * Finds the natural run starting at `lo`, reversing it if strictly descending.
 * @template T
 * @param {T[]} a
 * @param {number} lo
 * @param {Comparator<T>} compare
 * @returns {number} exclusive end of the (now non-descending) run
 */
function naturalRunEnd(a, lo, compare) {
  let hi = lo + 1;
  if (hi >= a.length) return hi;
  if (compare(a[hi], a[lo]) < 0) {
    // Strictly descending: a[i+1] < a[i] at every step (equal keys end the run).
    while (hi + 1 < a.length && compare(a[hi + 1], a[hi]) < 0) hi += 1;
    reverse(a, lo, hi);
  } else {
    while (hi + 1 < a.length && compare(a[hi + 1], a[hi]) >= 0) hi += 1;
  }
  return hi + 1;
}

/**
 * `a[lo..start-1]` is sorted; inserts `a[start..hi-1]` one by one, finding each
 * position by binary search for the UPPER bound (after equal keys: stability).
 * O(k log k) comparisons but O(k^2) moves for k elements, fine because k <= MIN_RUN.
 * @template T
 * @param {T[]} a
 * @param {number} lo
 * @param {number} hi exclusive
 * @param {number} start first unsorted index
 * @param {Comparator<T>} compare
 */
function binaryInsertionSort(a, lo, hi, start, compare) {
  for (let i = start; i < hi; i += 1) {
    const value = a[i];
    let left = lo;
    let right = i;
    while (left < right) {
      const mid = (left + right) >>> 1;
      if (compare(value, a[mid]) < 0) right = mid;
      else left = mid + 1;
    }
    for (let j = i; j > left; j -= 1) a[j] = a[j - 1];
    a[left] = value;
  }
}

/**
 * Merges runs while the stack invariants are violated (see {@link timSort}).
 * @template T
 * @param {T[]} a
 * @param {Array<{ start: number, length: number }>} runs
 * @param {Comparator<T>} compare
 */
function mergeCollapse(a, runs, compare) {
  while (runs.length > 1) {
    let k = runs.length - 2; // runs[k] = Y, runs[k+1] = X (top)
    const len = (/** @type {number} */ i) => runs[i].length;
    if ((k > 0 && len(k - 1) <= len(k) + len(k + 1)) || (k > 1 && len(k - 2) <= len(k - 1) + len(k))) {
      if (len(k - 1) < len(k + 1)) k -= 1; // merge Y with the smaller of Z and X
      mergeAt(a, runs, k, compare);
    } else if (len(k) <= len(k + 1)) {
      mergeAt(a, runs, k, compare);
    } else {
      break;
    }
  }
}

/**
 * Merges `runs[k]` with `runs[k + 1]` (adjacent in `a`); the left run wins ties.
 * @template T
 * @param {T[]} a
 * @param {Array<{ start: number, length: number }>} runs
 * @param {number} k
 * @param {Comparator<T>} compare
 */
function mergeAt(a, runs, k, compare) {
  const { start, length: leftLength } = runs[k];
  const rightLength = runs[k + 1].length;
  const left = a.slice(start, start + leftLength); // copy only the left run
  let i = 0;
  let j = start + leftLength;
  const end = j + rightLength;
  let out = start;
  // Invariant: a[start..out-1] is merged; `out < j` always, so we never overwrite unread right items.
  while (i < left.length && j < end) {
    if (compare(a[j], left[i]) < 0) a[out++] = a[j++];
    else a[out++] = left[i++]; // tie → left first: stability
  }
  while (i < left.length) a[out++] = left[i++];
  runs[k] = { start, length: leftLength + rightLength };
  runs.splice(k + 1, 1);
}

/**
 * Reverses `a[lo..hi]` (inclusive) in place.
 * @param {unknown[]} a
 * @param {number} lo
 * @param {number} hi
 */
function reverse(a, lo, hi) {
  for (; lo < hi; lo += 1, hi -= 1) [a[lo], a[hi]] = [a[hi], a[lo]];
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link timSort}: a small array, an input made of natural runs longer than
 * {@link TIM_SORT_MIN_RUN}, stability, a descending run and the edge cases.
 *
 * Run from `dsa/nodejs`: `node algorithms/sorting/timsort/tim-sort.js`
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

  console.log('== Timsort ==');
  const input = [5, 21, 7, 23, 19, 10, 2];
  run(`timSort(${show(input)})`, () => timSort(input));
  console.log(`input afterwards -> ${show(input)} (not mutated)`);
  console.log(`TIM_SORT_MIN_RUN -> ${TIM_SORT_MIN_RUN}`);
  // Two ascending runs of 40 (longer than MIN_RUN): Timsort finds them and only merges.
  const runs = [
    ...Array.from({ length: 40 }, (_, i) => 2 * i),
    ...Array.from({ length: 40 }, (_, i) => 2 * i + 1),
  ];
  run('two interleaved runs of 40 (evens then odds): first ten', () => timSort(runs).slice(0, 10));
  // A strictly descending run is reversed in place.
  run('strictly descending [6, 5, 4, 3, 2, 1]', () => timSort([6, 5, 4, 3, 2, 1]));
  const pairs = [[1, 'b'], [0, 'x'], [1, 'a']];
  run(`sort ${show(pairs)} by first item (stable)`, () => timSort(pairs, (p, q) => p[0] - q[0]));
  // There is no error path: every array is valid input.
  run('edge case: empty array', () => timSort([]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
