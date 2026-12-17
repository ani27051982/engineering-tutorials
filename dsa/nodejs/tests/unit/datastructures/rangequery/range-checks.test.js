// Unit tests for datastructures/rangequery/range-checks: shared index/range validation.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { checkInclusiveRange, checkRangeIndex, copyIntegers } from '../../../../datastructures/rangequery/range-checks.js';

describe('range checks', () => {
  it('indices must lie in [0, n)', () => {
    checkRangeIndex(0, 1);
    for (const bad of [-1, 1, 0.5]) assert.throws(() => checkRangeIndex(bad, 1), RangeError);
    assert.throws(() => checkRangeIndex(0, 0), RangeError);
  });

  it('ranges are inclusive and need l <= r inside [0, n)', () => {
    checkInclusiveRange(0, 0, 1);
    checkInclusiveRange(1, 3, 4);
    for (const [l, r] of [[2, 1], [-1, 0], [0, 4], [0, 0.5]]) {
      assert.throws(() => checkInclusiveRange(l, r, 4), RangeError);
    }
    assert.throws(() => checkInclusiveRange(0, 0, 0), RangeError, 'every range on an empty array is bad');
  });

  it('copyIntegers copies and rejects non-integers', () => {
    const input = [1, 2];
    const copy = copyIntegers(input);
    copy[0] = 9;
    assert.deepEqual(input, [1, 2]);
    assert.throws(() => copyIntegers([1, 2.5]), RangeError);
  });
});
