// Unit tests for algorithms/searching/interpolationsearch.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { interpolationSearch } from '../../../../../algorithms/searching/interpolationsearch/interpolation-search.js';
import { binarySearch } from '../../../../../algorithms/searching/binarysearch/binary-search.js';

describe('interpolationSearch', () => {
  it('returns -1 on an empty array', () => assert.equal(interpolationSearch([], 1), -1));
  it('hits uniform data on the first probe', () => {
    assert.equal(interpolationSearch([10, 20, 30, 40, 50, 60, 70, 80, 90, 100], 70), 6);
  });
  it('does not divide by zero when all values are equal', () => {
    assert.equal(interpolationSearch([5, 5, 5, 5], 5), 0);
    assert.equal(interpolationSearch([5, 5, 5, 5], 6), -1);
    assert.equal(interpolationSearch([5], 5), 0);
  });
  it('returns the leftmost copy after a hit in the middle of duplicates', () => {
    assert.equal(interpolationSearch([1, 2, 2, 2, 2, 2, 2, 2, 2, 100], 2), 1);
  });
  it('works on skewed (exponential) data, just more slowly', () => {
    const powers = Array.from({ length: 40 }, (_, i) => 2 ** i);
    assert.equal(interpolationSearch(powers, 2 ** 37), 37);
    assert.equal(interpolationSearch(powers, 3), -1);
  });
  it('stays exact when the probe product exceeds 2^53 (BigInt fallback)', () => {
    const big = [-(2 ** 52), -5, 0, 2 ** 52];
    const spread = Array.from({ length: 64 }, (_, i) => (i - 32) * 2 ** 46);
    assert.equal(interpolationSearch(big, -5), 1);
    assert.equal(interpolationSearch(spread, 31 * 2 ** 46), 63);
    assert.equal(interpolationSearch(spread, 31 * 2 ** 46 - 1), -1);
  });
  it('matches binarySearch on many sorted arrays with duplicates', () => {
    const a = [-9, -9, -3, 0, 0, 2, 7, 7, 7, 11, 40, 41];
    for (let len = 0; len <= a.length; len += 1) {
      const prefix = a.slice(0, len);
      for (let t = -12; t <= 45; t += 1) assert.equal(interpolationSearch(prefix, t), binarySearch(prefix, t));
    }
  });
});
