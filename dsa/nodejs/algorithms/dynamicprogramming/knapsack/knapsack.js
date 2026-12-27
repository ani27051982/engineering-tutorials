/**
 * 0/1 knapsack, bottom-up dynamic programming with a one-dimensional table.
 *
 * @module algorithms/dynamicprogramming/knapsack/knapsack
 *
 * @author Animesh Kumar Dubey
 */

/**
 * 0/1 knapsack: maximum total value with total weight <= capacity, each item used at most once.
 * One-dimensional table `best[c]`; capacities are scanned from HIGH to LOW so that
 * `best[c - w]` still refers to the previous item row (scanning upward would let an
 * item be taken twice, which solves the *unbounded* knapsack instead).
 * Time O(n * capacity), space O(capacity).
 * @param {readonly number[]} weights non-negative integers
 * @param {readonly number[]} values same length as `weights`
 * @param {number} capacity non-negative integer
 * @returns {number}
 * @throws {RangeError} if the arrays differ in length, capacity/weights are invalid, or the best
 *   total is above 2^53 - 1 (a larger sum of doubles would be rounded, not exact)
 */
export function knapsack(weights, values, capacity) {
  if (weights.length !== values.length) throw new RangeError('weights and values must have the same length');
  if (!Number.isInteger(capacity) || capacity < 0) throw new RangeError(`capacity must be a non-negative integer, got ${capacity}`);
  const best = new Array(capacity + 1).fill(0);
  weights.forEach((w, item) => {
    if (!Number.isInteger(w) || w < 0) throw new RangeError(`weights must be non-negative integers, got ${w}`);
    for (let c = capacity; c >= w; c -= 1) {
      best[c] = Math.max(best[c], best[c - w] + values[item]);
    }
  });
  if (best[capacity] > Number.MAX_SAFE_INTEGER) throw new RangeError('the best total is above 2^53 - 1, so it is not exact');
  return best[capacity];
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link knapsack}: the classic three-item example (greedy by value fails),
 * capacity 0, no items and the errors for mismatched or invalid input.
 *
 * Run from `dsa/nodejs`: `node algorithms/dynamicprogramming/knapsack/knapsack.js`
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

  console.log('== 0/1 knapsack ==');
  const weights = [10, 20, 30];
  const values = [60, 100, 120];
  // Best is items 2 and 3 (20 + 30 = 50 kg, value 220), not the "best ratio" item 1 first.
  run(`knapsack(${show(weights)}, ${show(values)}, 50)`, () => knapsack(weights, values, 50));
  run('knapsack([1, 3, 4, 5], [1, 4, 5, 7], 7)', () => knapsack([1, 3, 4, 5], [1, 4, 5, 7], 7));
  run('edge case: capacity 0', () => knapsack(weights, values, 0));
  run('edge case: no items', () => knapsack([], [], 10));
  run('error: 2 weights, 1 value', () => knapsack([1, 2], [3], 5));
  run('error: negative capacity', () => knapsack([1], [1], -1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
