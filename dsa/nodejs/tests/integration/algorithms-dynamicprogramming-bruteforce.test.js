// Integration 5: dynamic programming cross-checked against brute force on seeded random inputs.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { coinChange } from '../../algorithms/dynamicprogramming/coinchange/coin-change.js';
import { knapsack } from '../../algorithms/dynamicprogramming/knapsack/knapsack.js';
import { mulberry32, randomInt, randomInts } from '../helpers/random.js';

/**
 * Exhaustive coin change: try every count of the first coin, recurse on the rest.
 * Exponential, but fine for tiny inputs and obviously correct.
 * @returns {number} fewest coins, or Infinity if impossible
 */
function bruteCoins(coins, amount) {
  if (amount === 0) return 0;
  if (coins.length === 0) return Infinity;
  const [first, ...rest] = coins;
  let best = Infinity;
  for (let count = 0; count * first <= amount; count += 1) {
    best = Math.min(best, count + bruteCoins(rest, amount - count * first));
  }
  return best;
}

/** Exhaustive 0/1 knapsack over all 2^n subsets. */
function bruteKnapsack(weights, values, capacity) {
  let best = 0;
  for (let mask = 0; mask < 1 << weights.length; mask += 1) {
    let w = 0;
    let v = 0;
    for (let i = 0; i < weights.length; i += 1) {
      if (mask & (1 << i)) {
        w += weights[i];
        v += values[i];
      }
    }
    if (w <= capacity) best = Math.max(best, v);
  }
  return best;
}

describe('DP versus brute force', () => {
  it('coinChange matches exhaustive search', () => {
    const random = mulberry32(11);
    for (let trial = 0; trial < 200; trial += 1) {
      const coins = [...new Set(randomInts(random, randomInt(random, 1, 4), 1, 12))];
      const amount = randomInt(random, 0, 40);
      const brute = bruteCoins(coins, amount);
      assert.equal(coinChange(coins, amount), brute === Infinity ? -1 : brute, `coins=${coins} amount=${amount}`);
    }
  });

  it('knapsack matches exhaustive search', () => {
    const random = mulberry32(99);
    for (let trial = 0; trial < 200; trial += 1) {
      const n = randomInt(random, 0, 8);
      const weights = randomInts(random, n, 1, 10);
      const values = randomInts(random, n, 0, 20);
      const capacity = randomInt(random, 0, 30);
      assert.equal(knapsack(weights, values, capacity), bruteKnapsack(weights, values, capacity));
    }
  });
});
