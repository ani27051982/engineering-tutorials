/**
 * Shared helpers for the integer-key (non-comparison) sorts: counting, radix
 * and bucket sort. Not a lesson by itself and not re-exported by the barrel.
 *
 * These sorts index arrays by the key, so every key must be an integer. They
 * accept an optional key extractor so that whole records can be sorted by one
 * integer field (`countingSort(records, (r) => r[0])`), which is how their
 * stability is tested.
 *
 * @module algorithms/sorting/integer-keys
 *
 * @author Animesh Kumar Dubey
 */

/**
 * @template T
 * @callback KeyOf
 * @param {T} item
 * @returns {number} an integer key
 */

/**
 * Identity key: sorts plain integers by their own value.
 * @param {number} x
 * @returns {number}
 */
export const identityKey = (x) => x;

/**
 * Computes every key once, checks it is a safe integer and finds the range.
 * One plain loop (not `Math.min(...keys)`, which throws on very large arrays).
 * Time O(n), space O(n).
 * @template T
 * @param {readonly T[]} items non-empty
 * @param {KeyOf<T>} keyOf
 * @param {string} sortName used in the error message
 * @returns {{ keys: number[], min: number, max: number }}
 * @throws {TypeError} if a key is not a safe integer
 */
export function integerKeys(items, keyOf, sortName) {
  const keys = items.map((item) => keyOf(item));
  let min = keys[0];
  let max = keys[0];
  for (const key of keys) {
    if (!Number.isSafeInteger(key)) throw new TypeError(`${sortName} needs integer keys, got ${key}`);
    if (key < min) min = key;
    if (key > max) max = key;
  }
  return { keys, min, max };
}
