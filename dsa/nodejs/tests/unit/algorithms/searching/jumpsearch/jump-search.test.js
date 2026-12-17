// Unit tests for algorithms/searching/jumpsearch.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { jumpSearch } from '../../../../../algorithms/searching/jumpsearch/jump-search.js';
import { binarySearch } from '../../../../../algorithms/searching/binarysearch/binary-search.js';

describe('jumpSearch', () => {
  it('returns -1 on an empty array', () => assert.equal(jumpSearch([], 3), -1));
  it('finds first, last and middle elements', () => {
    const a = [1, 3, 5, 7, 9, 11, 13, 15, 17];
    assert.equal(jumpSearch(a, 1), 0);
    assert.equal(jumpSearch(a, 17), 8);
    assert.equal(jumpSearch(a, 13), 6);
  });
  it('returns -1 below, between and above the values', () => {
    const a = [1, 3, 5, 7, 9];
    assert.equal(jumpSearch(a, 0), -1);
    assert.equal(jumpSearch(a, 4), -1);
    assert.equal(jumpSearch(a, 10), -1);
  });
  it('returns the leftmost duplicate, also across block boundaries', () => {
    assert.equal(jumpSearch([2, 2, 2, 2, 2, 2, 2, 2, 2, 2], 2), 0);
    assert.equal(jumpSearch([1, 2, 3, 5, 5, 5, 5, 5, 5], 5), 3);
  });
  it('matches binarySearch for every target on every prefix of a sorted array', () => {
    const a = [-4, -4, 0, 1, 1, 1, 3, 8, 8, 9, 12, 12, 12, 12, 20];
    for (let len = 0; len <= a.length; len += 1) {
      const prefix = a.slice(0, len);
      for (let t = -6; t <= 22; t += 1) assert.equal(jumpSearch(prefix, t), binarySearch(prefix, t), `len ${len}, t ${t}`);
    }
  });
});
