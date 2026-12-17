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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link subsets}: every subset of three items in backtracking pre-order, the
 * 2^n count and the empty input.
 *
 * Run from `dsa/nodejs`: `node algorithms/backtracking/subsets/subsets.js`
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

  console.log('== Subsets (backtracking) ==');
  // Record the current subset, then extend it only with LATER items: no subset twice.
  run('subsets([1, 2, 3])', () => subsets([1, 2, 3]));
  run('subsets of 5 items: count (2^5 = 32)', () => subsets([1, 2, 3, 4, 5]).length);
  run('subsets(["x", "x"]) (duplicates not merged)', () => subsets(['x', 'x']));
  // There is no error path: [] has one subset, the empty set.
  run('edge case: subsets([])', () => subsets([]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
