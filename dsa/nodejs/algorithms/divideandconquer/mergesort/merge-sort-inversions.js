/**
 * Merge sort that also counts inversions: the "divide and conquer" framing of merge sort.
 *
 * @module algorithms/divideandconquer/mergesort/merge-sort-inversions
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @typedef {object} InversionCount
 * @property {number[]} sorted the input in ascending order (a new array)
 * @property {number} inversions number of pairs `i < j` with `items[i] > items[j]`
 */

/**
 * Sorts `items` and counts its inversions: pairs `i < j` with `items[i] > items[j]`
 * (equal values are NOT an inversion). The count measures how far from sorted the input is:
 * 0 when sorted, n(n-1)/2 when strictly decreasing.
 *
 * Divide: split in half. Conquer: sort and count each half recursively. Combine: merge, and
 * whenever the next value comes from the RIGHT half, it is smaller than every value still waiting
 * in the left half, so add `left.length - i` (all of them, in one step). On a tie take from the
 * LEFT half first, so equal values are never counted.
 *
 * Time O(n log n), space O(n) extra; recursion depth O(log n). Does not mutate `items`.
 * @param {readonly number[]} items
 * @returns {InversionCount}
 */
export function mergeSortCountInversions(items) {
  /**
   * @param {number[]} a
   * @returns {[number[], number]}
   */
  const sortCount = (a) => {
    if (a.length <= 1) return [a, 0];
    const mid = a.length >> 1;
    const [left, leftCount] = sortCount(a.slice(0, mid));
    const [right, rightCount] = sortCount(a.slice(mid));
    /** @type {number[]} */
    const merged = [];
    let inversions = leftCount + rightCount;
    let i = 0;
    let j = 0;
    while (i < left.length && j < right.length) {
      if (left[i] <= right[j]) { // `<=`: ties come from the left, so equal pairs are not counted
        merged.push(left[i]);
        i += 1;
      } else {
        merged.push(right[j]);
        inversions += left.length - i; // right[j] is smaller than every remaining left value
        j += 1;
      }
    }
    while (i < left.length) merged.push(left[i++]);
    while (j < right.length) merged.push(right[j++]);
    return [merged, inversions];
  };
  const [sorted, inversions] = sortCount([...items]);
  return { sorted, inversions };
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link mergeSortCountInversions}: the sorted output and inversion count for a
 * small array, sorted and reversed input, equal values and the empty array.
 *
 * Run from `dsa/nodejs`: `node algorithms/divideandconquer/mergesort/merge-sort-inversions.js`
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

  console.log('== Merge sort with inversion count ==');
  // Inversions of [2, 4, 1, 3, 5]: (2,1), (4,1), (4,3). The merge counts a whole block at once.
  run('mergeSortCountInversions([2, 4, 1, 3, 5])', () => mergeSortCountInversions([2, 4, 1, 3, 5]));
  run('sorted [1, 2, 3, 4] (0 inversions)', () => mergeSortCountInversions([1, 2, 3, 4]));
  run('reversed [4, 3, 2, 1] (n(n-1)/2 = 6)', () => mergeSortCountInversions([4, 3, 2, 1]));
  run('equal values [2, 2, 2] (not inversions)', () => mergeSortCountInversions([2, 2, 2]));
  // There is no error path: every numeric array is valid input.
  run('edge case: empty array', () => mergeSortCountInversions([]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
