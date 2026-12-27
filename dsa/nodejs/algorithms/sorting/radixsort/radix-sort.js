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
 * which are exact up to 2^53. Safe integers of opposite sign can be up to 2^54
 * apart, where shifted keys would be rounded and neighbours would tie. Then the
 * negatives and the rest are sorted on their own (each part spans less than
 * 2^53) and joined, which keeps the sort stable.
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
  if (!Number.isSafeInteger(span)) {
    return [...radixSort(input.filter((_, i) => keys[i] < 0), keyOf), ...radixSort(input.filter((_, i) => keys[i] >= 0), keyOf)];
  }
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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link radixSort}: multi-digit integers, negatives, records sorted by an
 * integer key (stable), the empty array and the error for a non-integer key.
 *
 * Run from `dsa/nodejs`: `node algorithms/sorting/radixsort/radix-sort.js`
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

  console.log('== Radix sort (LSD, base 10) ==');
  const input = [170, 45, 75, 90, 802, 24, 2, 66];
  run(`radixSort(${show(input)})`, () => radixSort(input));
  console.log(`input afterwards -> ${show(input)} (not mutated)`);
  // Digits come from key - min, so negatives sort correctly without special cases.
  run('with negatives [-45, 12, -3, 0, 7]', () => radixSort([-45, 12, -3, 0, 7]));
  const items = [['x', 21], ['y', 12], ['z', 21]];
  run(`sort ${show(items)} by number (stable)`, () => radixSort(items, (p) => p[1]));
  run('edge case: empty array', () => radixSort([]));
  run('error: non-integer key [3, "7"]', () => radixSort([3, /** @type {any} */ ('7')]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
