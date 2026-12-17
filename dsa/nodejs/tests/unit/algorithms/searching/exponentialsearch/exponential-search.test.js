// Unit tests for algorithms/searching/exponentialsearch.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { exponentialSearch } from '../../../../../algorithms/searching/exponentialsearch/exponential-search.js';
import { binarySearch } from '../../../../../algorithms/searching/binarysearch/binary-search.js';

describe('exponentialSearch', () => {
  it('returns -1 on an empty array', () => assert.equal(exponentialSearch([], 0), -1));
  it('finds index 0 without growing the bound', () => assert.equal(exponentialSearch([3, 6, 9], 3), 0));
  it('finds the last index when the bound overshoots n', () => {
    const a = Array.from({ length: 17 }, (_, i) => i * 3);
    assert.equal(exponentialSearch(a, 48), 16);
    assert.equal(exponentialSearch(a, 49), -1);
  });
  it('finds the README example', () => {
    assert.equal(exponentialSearch([0, 3, 6, 9, 12, 15, 18, 21, 24], 18), 6);
  });
  it('returns the leftmost duplicate', () => {
    assert.equal(exponentialSearch([4, 4, 4], 4), 0);
    assert.equal(exponentialSearch([1, 2, 5, 5, 5, 5, 5, 5, 5, 9], 5), 2);
  });
  it('matches binarySearch for every target on every prefix', () => {
    const a = [-2, -2, -1, 0, 3, 3, 3, 3, 3, 8, 13, 21, 21, 34, 55, 89, 89];
    for (let len = 0; len <= a.length; len += 1) {
      const prefix = a.slice(0, len);
      for (let t = -4; t <= 92; t += 1) assert.equal(exponentialSearch(prefix, t), binarySearch(prefix, t));
    }
  });
});
