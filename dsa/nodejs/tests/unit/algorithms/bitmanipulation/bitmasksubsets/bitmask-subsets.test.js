// Unit tests for algorithms/bitmanipulation/bitmasksubsets.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { bitmaskSubsets } from '../../../../../algorithms/bitmanipulation/bitmasksubsets/bitmask-subsets.js';

describe('bitmaskSubsets', () => {
  it('returns [[]] for no items', () => assert.deepEqual(bitmaskSubsets([]), [[]]));
  it('lists subsets in mask order', () => {
    assert.deepEqual(bitmaskSubsets([1, 2, 3]), [[], [1], [2], [1, 2], [3], [1, 3], [2, 3], [1, 2, 3]]);
  });
  it('keeps duplicates and works on any element type', () => {
    assert.deepEqual(bitmaskSubsets(['x', 'x']), [[], ['x'], ['x'], ['x', 'x']]);
  });
  it('accepts exactly 20 items', () => {
    const all = bitmaskSubsets(Array.from({ length: 20 }, (_, i) => i));
    assert.equal(all.length, 2 ** 20);
    assert.equal(all.at(-1).length, 20);
  });
  it('throws RangeError with more than 20 items', () => {
    assert.throws(() => bitmaskSubsets(Array.from({ length: 21 }, (_, i) => i)), RangeError);
  });
});
