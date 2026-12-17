/**
 * Remove duplicates from a sorted array with a slow and a fast pointer.
 *
 * @module algorithms/twopointers/removeduplicates/remove-duplicates
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Returns a NEW array with consecutive duplicates of a sorted array removed.
 * The write position (the end of `unique`) is the slow pointer; `fast` scans ahead.
 * Time O(n), space O(n) for the result (the input is not touched).
 * @template T
 * @param {readonly T[]} sorted
 * @returns {T[]}
 */
export function removeDuplicates(sorted) {
  const unique = [];
  for (let fast = 0; fast < sorted.length; fast += 1) {
    if (fast === 0 || sorted[fast] !== sorted[fast - 1]) unique.push(sorted[fast]);
  }
  return unique;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link removeDuplicates}: runs of equal values, the untouched input,
 * strings, an array with no duplicates and the empty array.
 *
 * Run from `dsa/nodejs`: `node algorithms/twopointers/removeduplicates/remove-duplicates.js`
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

  console.log('== Remove duplicates (slow/fast pointers) ==');
  const sorted = [1, 1, 2, 3, 3, 3, 7];
  run(`removeDuplicates(${show(sorted)})`, () => removeDuplicates(sorted));
  console.log(`input afterwards -> ${show(sorted)} (not mutated)`);
  run('removeDuplicates(["a", "a", "b", "c", "c"])', () => removeDuplicates(['a', 'a', 'b', 'c', 'c']));
  run('removeDuplicates([1, 2, 3]) (nothing to remove)', () => removeDuplicates([1, 2, 3]));
  // Only CONSECUTIVE copies are merged, which is why the input must be sorted.
  run('unsorted input [2, 1, 2] keeps both 2s', () => removeDuplicates([2, 1, 2]));
  // There is no error path: every array is valid input.
  run('edge case: empty array', () => removeDuplicates([]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
