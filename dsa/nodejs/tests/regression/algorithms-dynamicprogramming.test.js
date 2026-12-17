// Regression: fixtures/regression/algorithms/dynamicprogramming.json.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { fibonacciMemo, fibonacciBottomUp } from '../../algorithms/dynamicprogramming/fibonacci/fibonacci.js';
import { coinChange } from '../../algorithms/dynamicprogramming/coinchange/coin-change.js';
import { lcs } from '../../algorithms/dynamicprogramming/longestcommonsubsequence/longest-common-subsequence.js';
import { knapsack } from '../../algorithms/dynamicprogramming/knapsack/knapsack.js';

const fixture = loadFixture('algorithms/dynamicprogramming.json');

describe('fixture algorithms/dynamicprogramming.json', () => {
  for (const c of fixture.fibonacci) {
    it(`fibonacci(${c.n})`, () => {
      assert.equal(fibonacciMemo(c.n), c.expected);
      assert.equal(fibonacciBottomUp(c.n), c.expected);
    });
  }
  for (const c of fixture.coin_change) {
    it(`coin_change(${JSON.stringify(c.coins)}, ${c.amount})`, () => {
      assert.equal(coinChange(c.coins, c.amount), c.expected);
    });
  }
  for (const c of fixture.lcs) {
    it(`lcs("${c.a}", "${c.b}")`, () => assert.equal(lcs(c.a, c.b), c.expected));
  }
  for (const c of fixture.knapsack) {
    it(`knapsack(${JSON.stringify(c.weights)}, cap ${c.capacity})`, () => {
      assert.equal(knapsack(c.weights, c.values, c.capacity), c.expected);
    });
  }
});
