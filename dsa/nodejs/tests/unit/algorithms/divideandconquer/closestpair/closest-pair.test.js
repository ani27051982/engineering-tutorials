// Unit tests for algorithms/divideandconquer/closestpair.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { closestPair } from '../../../../../algorithms/divideandconquer/closestpair/closest-pair.js';

describe('closestPair', () => {
  it('returns the squared distance of two points', () => assert.equal(closestPair([[0, 0], [3, 4]]), 25));
  it('returns 0 for duplicate points', () => assert.equal(closestPair([[1, 1], [5, 5], [1, 1]]), 0));
  it('finds the pair in a larger set', () => {
    assert.equal(closestPair([[2, 3], [12, 30], [40, 50], [5, 1], [12, 10], [3, 4]]), 2);
  });
  it('handles collinear points (same x)', () => {
    assert.equal(closestPair([[0, 0], [0, 10], [0, 13], [0, 30], [0, 50]]), 9);
  });
  it('handles negative coordinates and does not mutate the input', () => {
    const points = Object.freeze([Object.freeze([-5, -5]), Object.freeze([5, 5]), Object.freeze([-4, -3])]);
    assert.equal(closestPair(points), 5);
  });
  it('throws RangeError with fewer than two points', () => {
    assert.throws(() => closestPair([]), RangeError);
    assert.throws(() => closestPair([[1, 2]]), RangeError);
  });
});
