/**
 * Jump search on a sorted array.
 *
 * @module algorithms/searching/jumpsearch/jump-search
 *
 * @author Animesh Kumar Dubey
 */
import { integerSqrt } from '../binarysearchonanswer/integer-sqrt.js';

/**
 * Jump search: hop forward in blocks of `floor(sqrt(n))`, then scan one block.
 *
 * We keep jumping while the LAST element of the current block, `sorted[end-1]`,
 * is `< target`: every element of that block is then `< target`, so the
 * leftmost copy cannot be in it. The first block whose last element is
 * `>= target` is the only one that can hold the leftmost copy; scan it left to
 * right and stop early at the first element greater than the target.
 * A block size of sqrt(n) balances the two phases (n/step jumps + step scans).
 * The block size uses integer square root, not `Math.sqrt`, so it is exact for
 * any length.
 *
 * Time O(sqrt n), space O(1).
 * @param {readonly number[]} sorted ascending array (duplicates allowed)
 * @param {number} target
 * @returns {number} LEFTMOST index of `target`, or -1
 */
export function jumpSearch(sorted, target) {
  const n = sorted.length;
  if (n === 0) return -1;
  const step = integerSqrt(n); // >= 1 because n >= 1
  let prev = 0;
  let end = step;
  while (end < n && sorted[end - 1] < target) {
    prev = end;
    end += step;
  }
  for (let i = prev; i < Math.min(end, n); i += 1) {
    if (sorted[i] === target) return i;
    if (sorted[i] > target) return -1;
  }
  return -1;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link jumpSearch}: a hit, the leftmost of duplicates, a miss, a target past
 * the end and the empty array.
 *
 * Run from `dsa/nodejs`: `node algorithms/searching/jumpsearch/jump-search.js`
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

  console.log('== Jump search ==');
  // 16 values: blocks of sqrt(16) = 4, so at most 4 jumps plus 4 linear steps.
  const sorted = [0, 1, 1, 2, 3, 5, 8, 13, 21, 34, 55, 89, 144, 233, 377, 610];
  run(`jumpSearch(fibonacci numbers, 55)`, () => jumpSearch(sorted, 55));
  run('jumpSearch(fibonacci numbers, 1) (leftmost of two 1s)', () => jumpSearch(sorted, 1));
  run('jumpSearch(fibonacci numbers, 4) (absent)', () => jumpSearch(sorted, 4));
  run('jumpSearch(fibonacci numbers, 1000) (beyond the last block)', () => jumpSearch(sorted, 1000));
  // There is no error path: a miss returns -1.
  run('edge case: empty array', () => jumpSearch([], 3));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
