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
