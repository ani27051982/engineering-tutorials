// Unit tests for algorithms/bitmanipulation/countsetbits.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { countSetBits } from '../../../../../algorithms/bitmanipulation/countsetbits/count-set-bits.js';

describe('countSetBits', () => {
  it('counts small values', () => {
    assert.deepEqual([0, 1, 2, 3, 4, 7, 8, 255].map(countSetBits), [0, 1, 1, 2, 1, 3, 1, 8]);
  });
  it('handles the top of the range', () => {
    assert.equal(countSetBits(2 ** 31 - 1), 31);
    assert.equal(countSetBits(2 ** 30), 1);
  });
  it('agrees with the binary string for a spread of values', () => {
    for (let n = 0; n < 5000; n += 37) assert.equal(countSetBits(n), n.toString(2).split('1').length - 1);
  });
  it('throws RangeError outside [0, 2^31) or for non-integers', () => {
    assert.throws(() => countSetBits(-1), RangeError);
    assert.throws(() => countSetBits(2 ** 31), RangeError);
    assert.throws(() => countSetBits(1.5), RangeError);
  });
});
