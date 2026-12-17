/**
 * All permutations by backtracking with a `used[]` array.
 *
 * @module algorithms/backtracking/permutations/permutations
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Every arrangement of `items` (n! lists). At each depth the search picks an unused POSITION,
 * scanning positions in increasing order, so the output is in lexicographic order of the index
 * sequences: `[3, 1, 2]` gives `[3,1,2], [3,2,1], [1,3,2], [1,2,3], [2,3,1], [2,1,3]`.
 * Equal values are not merged (`[1, 1, 2]` gives 6 lists). `[]` gives `[[]]`.
 *
 * Invariant: `current` holds the items at the positions marked in `used`, in pick order.
 * Choose, recurse, then un-choose restores exactly that state.
 *
 * Time O(n · n!) (n! leaves, each copied in O(n)), space O(n) besides the output.
 * Does not mutate `items`.
 * @template T
 * @param {readonly T[]} items
 * @returns {T[][]}
 */
export function permutations(items) {
  /** @type {T[][]} */
  const out = [];
  /** @type {T[]} */
  const current = [];
  const used = new Array(items.length).fill(false);
  const go = () => {
    if (current.length === items.length) {
      out.push([...current]); // a copy: `current` keeps changing
      return;
    }
    for (let i = 0; i < items.length; i += 1) {
      if (used[i]) continue;
      used[i] = true;
      current.push(items[i]);
      go();
      current.pop();
      used[i] = false;
    }
  };
  go();
  return out;
}
