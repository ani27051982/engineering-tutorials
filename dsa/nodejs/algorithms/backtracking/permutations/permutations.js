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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link permutations}: all orders of three items, the n! count, equal values
 * (not merged) and the empty input.
 *
 * Run from `dsa/nodejs`: `node algorithms/backtracking/permutations/permutations.js`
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

  console.log('== Permutations (backtracking) ==');
  // Choose an unused position, recurse, un-choose: positions are tried in increasing order.
  run('permutations([1, 2, 3])', () => permutations([1, 2, 3]));
  run('permutations(["a", "b", "c", "d"]).length (4! = 24)', () => permutations(['a', 'b', 'c', 'd']).length);
  // Equal values are not merged: [1, 1, 2] still gives 3! = 6 lists.
  run('permutations([1, 1, 2])', () => permutations([1, 1, 2]));
  // There is no error path: [] has exactly one arrangement, the empty one.
  run('edge case: permutations([])', () => permutations([]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
