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
});
