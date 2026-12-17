/**
 * All subsets by counting through bitmasks.
 *
 * @module algorithms/bitmanipulation/bitmasksubsets/bitmask-subsets
 *
 * @author Animesh Kumar Dubey
 */

/** Largest input accepted: 2^20 subsets is already about a million lists. */
const MAX_ITEMS = 20;

/**
 * Every subset of `items` in MASK order: for `mask = 0 .. 2^n - 1` (ascending), the subset holds
 * `items[i]` for every set bit `i` of `mask`, listed in index order.
 * `[1, 2, 3]` → `[], [1], [2], [1,2], [3], [1,3], [2,3], [1,2,3]`. Duplicates are not merged.
 *
 * Each integer in `[0, 2^n)` is one in/out choice per element, so counting through them visits
 * every subset exactly once with no recursion.
 *
 * Time O(n · 2^n), space O(n · 2^n) for the output. Does not mutate `items`.
 * @template T
 * @param {readonly T[]} items at most 20 of them
 * @returns {T[][]}
 * @throws {RangeError} with more than 20 items (checked before generating anything)
 */
export function bitmaskSubsets(items) {
  const n = items.length;
  if (n > MAX_ITEMS) throw new RangeError(`at most ${MAX_ITEMS} items, got ${n}`);
  /** @type {T[][]} */
  const out = [];
  for (let mask = 0; mask < 1 << n; mask += 1) { // up to and including 2^n - 1, the full set
    /** @type {T[]} */
    const subset = [];
    for (let i = 0; i < n; i += 1) {
      if ((mask >> i) & 1) subset.push(items[i]); // bit i ↔ items[i]
    }
    out.push(subset);
  }
  return out;
}
