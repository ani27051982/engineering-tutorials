// Unit tests for algorithms/divideandconquer/quickselect.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { quickselect } from '../../../../../algorithms/divideandconquer/quickselect/quickselect.js';

describe('quickselect', () => {
  it('finds the k-th smallest with 1-based k', () => {
    assert.equal(quickselect([3, 2, 1, 5, 6, 4], 2), 2);
    assert.equal(quickselect([3, 2, 3, 1, 2, 4, 5, 5, 6], 4), 3);
  });
  it('returns the minimum for k = 1 and the maximum for k = n', () => {
    assert.equal(quickselect([9, -4, 7], 1), -4);
    assert.equal(quickselect([9, -4, 7], 3), 9);
  });
  it('handles a single element, duplicates and sorted input', () => {
    assert.equal(quickselect([42], 1), 42);
    assert.equal(quickselect([5, 5, 5, 5], 3), 5);
    const sorted = Array.from({ length: 500 }, (_, i) => i);
    assert.equal(quickselect(sorted, 250), 249);
  });
  it('does not mutate the input', () => {
    const items = Object.freeze([4, 1, 3]);
    assert.equal(quickselect(items, 2), 3);
  });
  it('throws RangeError for k out of range or not an integer', () => {
    assert.throws(() => quickselect([1, 2, 3], 0), RangeError);
    assert.throws(() => quickselect([1, 2, 3], 4), RangeError);
    assert.throws(() => quickselect([], 1), RangeError);
    assert.throws(() => quickselect([1, 2], 1.5), RangeError);
  });
});
