/**
 * Counting sort for integers.
 *
 * @module algorithms/sorting/countingsort/counting-sort
 */

/**
 * Counting sort for integers: count each value, then emit them in order.
 *
 * Time O(n + k) and space O(k) where k = max - min + 1. Not comparison based,
 * so it beats the O(n log n) lower bound, but only when k is small.
 * The input is never mutated.
 *
 * @param {readonly number[]} input integers
 * @returns {number[]} new sorted array
 * @throws {TypeError} if an element is not an integer
 */
export function countingSort(input) {
  if (input.length === 0) return [];
  for (const x of input) {
    if (!Number.isInteger(x)) throw new TypeError(`countingSort needs integers, got ${x}`);
  }
  // Shift by `min` so negative numbers map to valid array indices.
  // A loop (not Math.min(...input)) avoids "too many arguments" on huge arrays.
  let min = input[0];
  let max = input[0];
  for (const x of input) {
    if (x < min) min = x;
    if (x > max) max = x;
  }
  const counts = new Array(max - min + 1).fill(0);
  for (const x of input) counts[x - min] += 1;

  const out = [];
  for (let offset = 0; offset < counts.length; offset += 1) {
    for (let c = 0; c < counts[offset]; c += 1) out.push(offset + min);
  }
  return out;
}
