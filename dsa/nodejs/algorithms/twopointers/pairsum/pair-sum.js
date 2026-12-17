/**
 * Pair sum on a sorted array, with pointers moving in from both ends.
 *
 * @module algorithms/twopointers/pairsum/pair-sum
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Finds indices `[i, j]` (i < j) of a sorted array whose values add up to `target`.
 * If the sum is too small, only moving `i` right can increase it; if too large,
 * only moving `j` left can decrease it. So no pair is ever skipped.
 * Time O(n), space O(1).
 * @param {readonly number[]} sorted ascending array
 * @param {number} target
 * @returns {number[]} `[i, j]`, or `[]` if no pair exists
 */
export function pairSum(sorted, target) {
  let i = 0;
  let j = sorted.length - 1;
  // `i < j` (not `<=`): an element must not pair with itself.
  while (i < j) {
    const sum = sorted[i] + sorted[j];
    if (sum === target) return [i, j];
    if (sum < target) i += 1;
    else j -= 1;
  }
  return [];
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link pairSum}: a pair found by closing the two pointers, negatives, no
 * pair at all and the arrays too short to hold a pair.
 *
 * Run from `dsa/nodejs`: `node algorithms/twopointers/pairsum/pair-sum.js`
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

  console.log('== Pair sum (two pointers on a sorted array) ==');
  const sorted = [1, 2, 4, 7, 11, 15];
  // 1 + 15 = 16 > 15, so j moves left; 1 + 11 = 12 < 15, so i moves right; ... 4 + 11 = 15.
  run(`pairSum(${show(sorted)}, 15)`, () => pairSum(sorted, 15));
  run('pairSum([-8, -3, 0, 5, 9], 6) (negatives)', () => pairSum([-8, -3, 0, 5, 9], 6));
  run(`pairSum(${show(sorted)}, 100) (no pair)`, () => pairSum(sorted, 100));
  // There is no error path: "no pair" is the empty list, including for 0 or 1 elements.
  run('edge case: one element [5], target 10', () => pairSum([5], 10));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
