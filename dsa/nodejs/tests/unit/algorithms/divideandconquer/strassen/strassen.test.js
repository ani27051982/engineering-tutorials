// Unit tests for algorithms/divideandconquer/strassen.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { strassen } from '../../../../../algorithms/divideandconquer/strassen/strassen.js';

describe('strassen', () => {
  it('multiplies 1x1 and 2x2 matrices', () => {
    assert.deepEqual(strassen([[3]], [[-4]]), [[-12]]);
    assert.deepEqual(strassen([[1, 2], [3, 4]], [[5, 6], [7, 8]]), [[19, 22], [43, 50]]);
  });
  it('pads non-power-of-two sizes and cuts the result back', () => {
    assert.deepEqual(strassen([[1, 2, 3], [4, 5, 6]], [[7, 8], [9, 10], [11, 12]]), [[58, 64], [139, 154]]);
  });
  it('handles row and column vectors', () => {
    assert.deepEqual(strassen([[1, 2, 3]], [[4], [5], [6]]), [[32]]);
    assert.deepEqual(strassen([[1], [2]], [[3, 4]]), [[3, 4], [6, 8]]);
  });
  it('multiplies by the identity', () => {
    const a = [[2, -1, 0, 5, 1], [0, 3, 3, 1, 2], [7, 0, 1, -2, 4], [1, 1, 1, 1, 1], [9, 8, 7, 6, 5]];
    const id = a.map((_, i) => a.map((__, j) => (i === j ? 1 : 0)));
    assert.deepEqual(strassen(a, id), a);
    assert.deepEqual(strassen(id, a), a);
  });
  it('returns 0, never -0, for a zero times a negative number', () => {
    assert.deepEqual(strassen([[0]], [[-1]]), [[0]]);
    assert.deepEqual(strassen([[2, 0], [-1, -3], [-3, -3]], [[0, 0, 0, -2], [3, -3, 0, -3]]),
      [[0, 0, 0, -4], [-9, 9, 0, 11], [-9, 9, 0, 15]]);
  });
  it('does not mutate the inputs', () => {
    const a = Object.freeze([Object.freeze([1, 2])]);
    const b = Object.freeze([Object.freeze([3]), Object.freeze([4])]);
    assert.deepEqual(strassen(a, b), [[11]]);
  });
  it('throws RangeError on empty, ragged or mismatched matrices', () => {
    assert.throws(() => strassen([], [[1]]), RangeError);
    assert.throws(() => strassen([[]], [[1]]), RangeError);
    assert.throws(() => strassen([[1, 2], [3]], [[1], [2]]), RangeError);
    assert.throws(() => strassen([[1, 2]], [[1, 2]]), RangeError);
  });
  it('refuses to round: intermediate values above 2^53 - 1 throw', () => {
    // Every entry of the true product fits (the last one is -506014963777119), but M1 multiplies
    // two sums of about 1.3 * 10^8 and 7.5 * 10^7 and passes 2^53.
    const a = [[66605591, 64311567], [-31047581, 62915425]];
    const b = [[57947497, 50193224], [-5607685, 16726633]];
    assert.throws(() => strassen(a, b), RangeError);
    // Entries up to 3 * 10^7 are always safe for a 2 x 2 product.
    const m = 3e7;
    assert.deepEqual(strassen([[m, m], [m, m]], [[m, m], [m, m]]), [[2 * m * m, 2 * m * m], [2 * m * m, 2 * m * m]]);
  });
});
