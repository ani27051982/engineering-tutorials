/**
 * LSD radix sort, base 10, for integer keys (negatives included).
 *
 * @module algorithms/sorting/radixsort/radix-sort
 *
 * @author Animesh Kumar Dubey
 */
import { identityKey, integerKeys } from '../integer-keys.js';

/** @template T @typedef {import('../integer-keys.js').KeyOf<T>} KeyOf */

/** Digits per pass. Base 10 keeps the lesson readable; real code uses 256 or 65536. */
const BASE = 10;

/**
 * LSD (least significant digit first) radix sort.
 *
 * Each pass distributes the elements by ONE digit into ten buckets, in input
 * order, and concatenates the buckets. Every pass is stable, and that is the
 * whole correctness argument: after the pass on digit d, elements are sorted
 * by their last d+1 digits, because ties on digit d keep the order produced by
 * the earlier passes.
 *
 * Negatives: digits are taken from the SHIFTED key `key - min` (always >= 0).
 * Shifting every key by the same amount keeps their order, and because whole
 * elements move (not keys) nothing needs un-shifting. Splitting negatives off
 * and reversing them instead would break stability, and `-45 % 10` is `-5` in
 * JavaScript, a classic source of bucket index -5.
 * Passes continue while `place <= max - min` (always at least one pass).
 * `max - min` reaches 2·10^9 for keys in [-10^9, 10^9]: fine for JS numbers,
 * which are exact up to 2^53.
 *
 * Time O(d·(n + BASE)), d = number of digits of `max - min`. Space O(n + BASE).
 * Stable. The input is never mutated.
 *
 * @template T
 * @param {readonly T[]} input integers, or records with an integer key
 * @param {KeyOf<T>} [keyOf] integer key of an element; defaults to the element itself
 * @returns {T[]} new array sorted by key
 * @throws {TypeError} if a key is not an integer
 */
export function radixSort(input, keyOf = /** @type {KeyOf<T>} */ (identityKey)) {
  if (input.length === 0) return [];
  const { keys, min, max } = integerKeys(input, keyOf, 'radixSort');
  const span = max - min;
  // Pair each element with its shifted key so the key is computed only once.
  let entries = input.map((item, i) => ({ item, shifted: keys[i] - min }));
  let place = 1;
  do {
    /** @type {Array<typeof entries>} */
    const buckets = Array.from({ length: BASE }, () => []);
    for (const entry of entries) buckets[Math.floor(entry.shifted / place) % BASE].push(entry);
    entries = buckets.flat();
    place *= BASE;
  } while (place <= span);
  return entries.map((entry) => entry.item);
}
