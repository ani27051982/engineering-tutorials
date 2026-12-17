// Unit tests for algorithms/dynamicprogramming/fibonacci.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  fibonacci, fibonacciMemo, fibonacciBottomUp, MAX_SAFE_FIBONACCI_N,
} from '../../../../../algorithms/dynamicprogramming/fibonacci/fibonacci.js';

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
