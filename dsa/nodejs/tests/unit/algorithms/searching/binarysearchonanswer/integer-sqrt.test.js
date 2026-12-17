// Unit tests for algorithms/searching/binarysearchonanswer: integerSqrt.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { integerSqrt } from '../../../../../algorithms/searching/binarysearchonanswer/integer-sqrt.js';

describe('integerSqrt', () => {
  it('returns floor(sqrt(n))', () => {
    const expected = [[0, 0], [1, 1], [2, 1], [3, 1], [4, 2], [15, 3], [16, 4], [17, 4], [1_000_000, 1000]];
    for (const [n, root] of expected) assert.equal(integerSqrt(n), root, `n=${n}`);
  });
  it('is exact up to Number.MAX_SAFE_INTEGER', () => {
    assert.equal(integerSqrt(Number.MAX_SAFE_INTEGER), 94906265);
  });
  it('rejects negative and fractional input', () => {
    assert.throws(() => integerSqrt(-1), RangeError);
    assert.throws(() => integerSqrt(2.5), RangeError);
  });
});
