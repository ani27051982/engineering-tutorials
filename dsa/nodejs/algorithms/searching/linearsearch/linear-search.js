/**
 * Linear search.
 *
 * @module algorithms/searching/linearsearch/linear-search
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Index of the first element strictly equal (`===`) to `target`. Works on unsorted data.
 * Time O(n), space O(1).
 * @template T
 * @param {readonly T[]} array
 * @param {T} target
 * @returns {number} index, or -1 if absent
 */
export function linearSearch(array, target) {
  for (let i = 0; i < array.length; i += 1) {
    if (array[i] === target) return i;
  }
  return -1;
}
