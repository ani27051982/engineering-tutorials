/**
 * All subsets (the power set) by backtracking, in pre-order.
 *
 * @module algorithms/backtracking/subsets/subsets
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Every subset of `items` (2^n lists) in backtracking pre-order:
 * `go(start)` records a copy of `current`, then for each `i` in `start..n-1` pushes
 * `items[i]`, recurses with `go(i + 1)` and pops. Only later indices are added, so each subset
 * appears once and keeps the input order.
 * `[1, 2, 3]` → `[], [1], [1,2], [1,2,3], [1,3], [2], [2,3], [3]`. `[]` → `[[]]`.
 * Duplicated values are not merged.
 *
 * Time O(n · 2^n), space O(n) besides the output. Does not mutate `items`.
 * @template T
 * @param {readonly T[]} items
 * @returns {T[][]}
 */
export function subsets(items) {
  /** @type {T[][]} */
  const out = [];
  /** @type {T[]} */
  const current = [];
  /** @param {number} start first index that may still be added */
  const go = (start) => {
    out.push([...current]); // every node of the search tree is a subset, not just the leaves
    for (let i = start; i < items.length; i += 1) {
      current.push(items[i]);
      go(i + 1);
      current.pop();
    }
  };
  go(0);
  return out;
}
