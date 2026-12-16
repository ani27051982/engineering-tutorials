// Unit tests for algorithms/dynamicprogramming.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  fibonacci, fibonacciMemo, fibonacciBottomUp, MAX_SAFE_FIBONACCI_N, coinChange, lcs, knapsack,
} from '../../algorithms/dynamicprogramming/dynamic-programming.js';

describe('fibonacci', () => {
  it('memoized and bottom-up agree for every supported n', () => {
    for (let n = 0; n <= MAX_SAFE_FIBONACCI_N; n += 1) {
      assert.equal(fibonacciMemo(n), fibonacciBottomUp(n), `n=${n}`);
    }
  });
  it('known values, exact up to fib(78)', () => {
    assert.equal(fibonacci(0), 0);
    assert.equal(fibonacci(1), 1);
    assert.equal(fibonacci(10), 55);
    assert.equal(fibonacci(78), 8944394323791464);
    assert.ok(Number.isSafeInteger(fibonacci(78)));
  });
  it('rejects n outside 0..78', () => {
    assert.throws(() => fibonacciMemo(-1), RangeError);
    assert.throws(() => fibonacciBottomUp(79), RangeError);
  });
});

describe('coinChange', () => {
  it('beats greedy', () => assert.equal(coinChange([1, 3, 4], 6), 2));
  it('returns -1 when impossible and 0 for amount 0', () => {
    assert.equal(coinChange([2], 3), -1);
    assert.equal(coinChange([1], 0), 0);
    assert.equal(coinChange([], 5), -1);
  });
  it('validates input', () => {
    assert.throws(() => coinChange([0], 3), RangeError);
    assert.throws(() => coinChange([1], -1), RangeError);
  });
});

describe('lcs', () => {
  it('computes subsequence length', () => {
    assert.equal(lcs('abcde', 'ace'), 3);
    assert.equal(lcs('abc', 'def'), 0);
    assert.equal(lcs('', 'abc'), 0);
  });
});

describe('knapsack', () => {
  it('uses each item at most once', () => {
    assert.equal(knapsack([1, 3, 4, 5], [1, 4, 5, 7], 7), 9);
    assert.equal(knapsack([2], [3], 4), 3); // unbounded would give 6
  });
  it('handles empty input and items that never fit', () => {
    assert.equal(knapsack([], [], 10), 0);
    assert.equal(knapsack([5], [10], 4), 0);
  });
  it('validates input', () => {
    assert.throws(() => knapsack([1], [], 3), RangeError);
    assert.throws(() => knapsack([1], [1], -1), RangeError);
  });
});
