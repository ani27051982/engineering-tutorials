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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link linearSearch}: a hit, the first of several equal values, a miss, an
 * unsorted array of strings and the empty array.
 *
 * Run from `dsa/nodejs`: `node algorithms/searching/linearsearch/linear-search.js`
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

  console.log('== Linear search ==');
  const xs = [7, 3, 9, 3, 5];
  run(`linearSearch(${show(xs)}, 9)`, () => linearSearch(xs, 9));
  // Scanning left to right means the FIRST match wins.
  run(`linearSearch(${show(xs)}, 3) (first of two 3s)`, () => linearSearch(xs, 3));
  run(`linearSearch(${show(xs)}, 4) (absent)`, () => linearSearch(xs, 4));
  // No ordering needed, so it works on any values compared with ===.
  run('linearSearch(["pear", "fig", "kiwi"], "kiwi")', () => linearSearch(['pear', 'fig', 'kiwi'], 'kiwi'));
  // There is no error path: a miss (or an empty array) is reported as -1, not thrown.
  run('edge case: empty array', () => linearSearch([], 1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
