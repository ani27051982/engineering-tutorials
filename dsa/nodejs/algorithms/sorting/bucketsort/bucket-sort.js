/**
 * Bucket sort for integer keys.
 *
 * @module algorithms/sorting/bucketsort/bucket-sort
 *
 * @author Animesh Kumar Dubey
 */
import { identityKey, integerKeys } from '../integer-keys.js';

/** @template T @typedef {import('../integer-keys.js').KeyOf<T>} KeyOf */

/**
 * Bucket sort: scatter the elements into `n` equal-width buckets over
 * `[min, max]`, insertion-sort each bucket, concatenate.
 *
 * Bucket index: `floor((key - min) * n / (max - min + 1))`, always in `[0, n-1]`.
 * Dividing by `max - min` instead (a classic bug) sends the maximum to bucket n,
 * one past the end. Multiply BEFORE dividing so integer division does not lose
 * the fraction. The product reaches about `n · 2·10^9`, which needs 64-bit
 * integers in typed languages; JS numbers are exact while it stays below 2^53.
 * Past that the quotient is rounded. Rounding never reverses the order of two
 * keys, but for a span above 2^52 it can lift the index of the largest keys to
 * n, so the index is capped at n - 1.
 *
 * Elements are distributed in input order and each bucket is sorted with a
 * stable insertion sort, so the result is stable too.
 * With uniformly spread keys each bucket holds O(1) elements on average, so the
 * expected time is O(n); if every key lands in one bucket it degrades to the
 * insertion sort's O(n^2).
 *
 * Time O(n) expected for uniform data, O(n^2) worst. Space O(n).
 * Stable. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input integers, or records with an integer key
 * @param {KeyOf<T>} [keyOf] integer key of an element; defaults to the element itself
 * @returns {T[]} new array sorted by key
 * @throws {TypeError} if a key is not an integer
 */
export function bucketSort(input, keyOf = /** @type {KeyOf<T>} */ (identityKey)) {
  const n = input.length;
  if (n === 0) return [];
  const { keys, min, max } = integerKeys(input, keyOf, 'bucketSort');
  const width = max - min + 1;
  /** @type {Array<Array<{ item: T, key: number }>>} */
  const buckets = Array.from({ length: n }, () => []);
  input.forEach((item, i) => {
    const index = Math.min(n - 1, Math.floor(((keys[i] - min) * n) / width));
    buckets[index].push({ item, key: keys[i] });
  });

  const out = [];
  for (const bucket of buckets) {
    // Insertion sort inside the bucket; `>` (not `>=`) keeps equal keys in order.
    for (let i = 1; i < bucket.length; i += 1) {
      const entry = bucket[i];
      let j = i - 1;
      while (j >= 0 && bucket[j].key > entry.key) {
        bucket[j + 1] = bucket[j];
        j -= 1;
      }
      bucket[j + 1] = entry;
    }
    for (const { item } of bucket) out.push(item);
  }
  return out;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link bucketSort}: evenly spread integers, records sorted by an integer key
 * (stable), all keys in one bucket, the empty array and the error for a non-integer key.
 *
 * Run from `dsa/nodejs`: `node algorithms/sorting/bucketsort/bucket-sort.js`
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

  console.log('== Bucket sort ==');
  const input = [42, 32, 33, 52, 37, 47, 51];
  run(`bucketSort(${show(input)})`, () => bucketSort(input));
  console.log(`input afterwards -> ${show(input)} (not mutated)`);
  const scores = [['ann', 7], ['bob', 3], ['cy', 7], ['dee', 1]];
  run(`sort ${show(scores)} by score (stable)`, () => bucketSort(scores, (p) => p[1]));
  // Equal keys all land in one bucket: still correct, just insertion-sort speed.
  run('all equal [5, 5, 5]', () => bucketSort([5, 5, 5]));
  run('edge case: empty array', () => bucketSort([]));
  run('error: non-integer key [1, NaN]', () => bucketSort([1, NaN]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
