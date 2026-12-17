/**
 * Counting sort for integer keys.
 *
 * @module algorithms/sorting/countingsort/counting-sort
 *
 * @author Animesh Kumar Dubey
 */
import { identityKey, integerKeys } from '../integer-keys.js';

/** @template T @typedef {import('../integer-keys.js').KeyOf<T>} KeyOf */

/**
 * Counting sort: count each key, turn the counts into end positions, then
 * place every element directly into its slot.
 *
 * Steps (k = max - min + 1):
 * 1. `counts[key - min] += 1` (the shift by `min` makes negative keys valid indices);
 * 2. prefix sums: `counts[i]` becomes one past the last slot for key `min + i`;
 * 3. walk the input RIGHT to LEFT, decrement the key's end position and put
 *    the element there. The last equal key fills the last slot, so equal keys
 *    keep their input order: this right-to-left walk is what makes it STABLE
 *    (a left-to-right walk with end positions would reverse equal keys).
 *
 * Not comparison based, so it beats the O(n log n) lower bound, but only when
 * k is small: memory is O(k), unsuitable for a range like [-10^9, 10^9].
 *
 * Time O(n + k), space O(n + k). Stable. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input integers, or records with an integer key
 * @param {KeyOf<T>} [keyOf] integer key of an element; defaults to the element itself
 * @returns {T[]} new array sorted by key
 * @throws {TypeError} if a key is not an integer
 */
export function countingSort(input, keyOf = /** @type {KeyOf<T>} */ (identityKey)) {
  if (input.length === 0) return [];
  const { keys, min, max } = integerKeys(input, keyOf, 'countingSort');
  const counts = new Array(max - min + 1).fill(0);
  for (const key of keys) counts[key - min] += 1;
  for (let i = 1; i < counts.length; i += 1) counts[i] += counts[i - 1];

  const out = new Array(input.length);
  for (let i = input.length - 1; i >= 0; i -= 1) {
    const slot = keys[i] - min;
    counts[slot] -= 1;
    out[counts[slot]] = input[i];
  }
  return out;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link countingSort}: small integers (negatives too), records sorted by an
 * integer key (stable), the empty array and the error for a non-integer key.
 *
 * Run from `dsa/nodejs`: `node algorithms/sorting/countingsort/counting-sort.js`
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

  console.log('== Counting sort ==');
  const input = [4, 2, 2, 8, 3, 3, 1];
  run(`countingSort(${show(input)})`, () => countingSort(input));
  console.log(`input afterwards -> ${show(input)} (not mutated)`);
  // Keys are shifted by the minimum, so negatives need no special case.
  run('with negatives [3, -1, 0, -5, 2]', () => countingSort([3, -1, 0, -5, 2]));
  // Records: count by key, then place in input order, so equal keys stay in order (stable).
  const people = [['ann', 30], ['bob', 25], ['cy', 30], ['dee', 25]];
  run(`sort ${show(people)} by age (stable)`, () => countingSort(people, (p) => p[1]));
  run('edge case: empty array', () => countingSort([]));
  run('error: non-integer key [1, 2.5]', () => countingSort([1, 2.5]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
