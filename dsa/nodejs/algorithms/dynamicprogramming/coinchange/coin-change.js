/**
 * Coin change (minimum number of coins), bottom-up dynamic programming.
 *
 * @module algorithms/dynamicprogramming/coinchange/coin-change
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Minimum number of coins summing to `amount` (unlimited coins of each value).
 * `best[x]` = fewest coins for amount x; `best[x] = 1 + min(best[x - c])`.
 * Greedy (largest coin first) is WRONG in general: coins [1, 3, 4], amount 6 → greedy 3, optimal 2.
 * Time O(amount * coins.length), space O(amount).
 * @param {readonly number[]} coins positive integers
 * @param {number} amount non-negative integer
 * @returns {number} minimum coin count, or -1 if the amount cannot be made
 * @throws {RangeError} on a negative amount or a non-positive coin
 */
export function coinChange(coins, amount) {
  if (!Number.isInteger(amount) || amount < 0) throw new RangeError(`amount must be a non-negative integer, got ${amount}`);
  for (const c of coins) {
    if (!Number.isInteger(c) || c <= 0) throw new RangeError(`coins must be positive integers, got ${c}`);
  }
  // `amount + 1` acts as infinity: no solution can use more than `amount` coins (of value >= 1).
  const impossible = amount + 1;
  const best = new Array(amount + 1).fill(impossible);
  best[0] = 0;
  for (let x = 1; x <= amount; x += 1) {
    for (const c of coins) {
      if (c <= x && best[x - c] + 1 < best[x]) best[x] = best[x - c] + 1;
    }
  }
  return best[amount] > amount ? -1 : best[amount];
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link coinChange}: a normal amount, the case where greedy is wrong, an
 * impossible amount, amount 0 and the errors for invalid coins or amounts.
 *
 * Run from `dsa/nodejs`: `node algorithms/dynamicprogramming/coinchange/coin-change.js`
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

  console.log('== Coin change (fewest coins) ==');
  run('coinChange([1, 2, 5], 11) (5 + 5 + 1)', () => coinChange([1, 2, 5], 11));
  // Greedy would take 4 + 1 + 1 (3 coins); the table finds 3 + 3 (2 coins).
  run('coinChange([1, 3, 4], 6)', () => coinChange([1, 3, 4], 6));
  run('coinChange([2], 3) (impossible)', () => coinChange([2], 3));
  run('edge case: coinChange([1, 2], 0)', () => coinChange([1, 2], 0));
  run('error: coin 0', () => coinChange([0, 1], 3));
  run('error: amount -5', () => coinChange([1], -5));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
