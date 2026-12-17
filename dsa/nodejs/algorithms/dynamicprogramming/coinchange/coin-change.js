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
