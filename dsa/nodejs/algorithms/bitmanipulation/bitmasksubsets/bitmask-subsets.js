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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link bitmaskSubsets}: every subset of three items in mask order, the
 * empty input and the error above 20 items.
 *
 * Run from `dsa/nodejs`: `node algorithms/bitmanipulation/bitmasksubsets/bitmask-subsets.js`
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

  console.log('== Subsets by bitmask ==');
  const items = ['a', 'b', 'c'];
  // Mask m = 0..7: bit i set means items[i] is in the subset.
  const all = bitmaskSubsets(items);
  all.forEach((subset, mask) => console.log(`mask ${mask.toString(2).padStart(3, '0')} -> ${show(subset)}`));
  run('edge case: bitmaskSubsets([])', () => bitmaskSubsets([]));
  // 2^21 subsets would be millions of arrays: the lesson refuses before allocating any.
  run('error: 21 items', () => bitmaskSubsets(Array.from({ length: 21 }, (_, i) => i)));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
