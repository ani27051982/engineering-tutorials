// Unit tests for algorithms/searching/binarysearch: binarySearch, lowerBound, searchRotated.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { binarySearch, lowerBound, searchRotated } from '../../../../../algorithms/searching/binarysearch/binary-search.js';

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
