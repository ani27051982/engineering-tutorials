// Unit tests for algorithms/searching.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  linearSearch, binarySearch, lowerBound, searchRotated, integerSqrt,
} from '../../algorithms/searching/searching.js';

describe('linearSearch', () => {
  it('finds the first match in unsorted data', () => {
    assert.equal(linearSearch([4, 2, 9, 2], 2), 1);
    assert.equal(linearSearch([4, 2, 9], 7), -1);
    assert.equal(linearSearch([], 1), -1);
  });
});

describe('binarySearch', () => {
  it('returns the leftmost index of duplicates', () => {
    assert.equal(binarySearch([1, 2, 2, 2, 3], 2), 1);
  });
  it('returns -1 when absent, below or above range, or empty', () => {
    assert.equal(binarySearch([1, 3, 5], 4), -1);
    assert.equal(binarySearch([1, 3, 5], -10), -1);
    assert.equal(binarySearch([1, 3, 5], 10), -1);
    assert.equal(binarySearch([], 3), -1);
  });
  it('finds first and last elements', () => {
    assert.equal(binarySearch([1, 3, 5, 7, 9], 1), 0);
    assert.equal(binarySearch([1, 3, 5, 7, 9], 9), 4);
  });
});

describe('lowerBound', () => {
  it('returns the insertion point', () => {
    assert.equal(lowerBound([1, 3, 5, 7, 9], 6), 3);
    assert.equal(lowerBound([1, 3, 5], 10), 3);
    assert.equal(lowerBound([1, 3, 5], -10), 0);
    assert.equal(lowerBound([], 1), 0);
  });
});

describe('searchRotated', () => {
  const rotated = [4, 5, 6, 7, 0, 1, 2];
  it('finds every element of a rotated array', () => {
    rotated.forEach((value, index) => assert.equal(searchRotated(rotated, value), index));
  });
  it('works on unrotated and tiny arrays, returns -1 when missing', () => {
    assert.equal(searchRotated([1, 2, 3], 3), 2);
    assert.equal(searchRotated(rotated, 3), -1);
    assert.equal(searchRotated([], 3), -1);
    assert.equal(searchRotated([1], 1), 0);
  });
});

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
