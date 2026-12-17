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
    buckets[Math.floor(((keys[i] - min) * n) / width)].push({ item, key: keys[i] });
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
