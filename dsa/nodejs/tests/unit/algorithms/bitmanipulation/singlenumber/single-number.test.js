// Unit tests for algorithms/bitmanipulation/singlenumber.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { singleNumber } from '../../../../../algorithms/bitmanipulation/singlenumber/single-number.js';

describe('singleNumber', () => {
  it('returns the only element', () => assert.equal(singleNumber([7]), 7));
  it('finds the lonely value in any position', () => {
    assert.equal(singleNumber([2, 2, 1]), 1);
    assert.equal(singleNumber([4, 1, 2, 1, 2]), 4);
    assert.equal(singleNumber([1, 3, 1]), 3);
  });
  it('handles negatives and zero', () => {
    assert.equal(singleNumber([-5, 3, 3]), -5);
    assert.equal(singleNumber([0, 9, 9]), 0);
  });
  it('throws RangeError on an empty array', () => assert.throws(() => singleNumber([]), RangeError));
});
