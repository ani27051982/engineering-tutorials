// Unit tests for algorithms/searching/ternarysearch.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { ternarySearch } from '../../../../../algorithms/searching/ternarysearch/ternary-search.js';

describe('ternarySearch', () => {
  it('throws RangeError on an empty array', () => assert.throws(() => ternarySearch([]), RangeError));
  it('handles one, two and three elements', () => {
    assert.equal(ternarySearch([9]), 0);
    assert.equal(ternarySearch([1, 2]), 1);
    assert.equal(ternarySearch([2, 1]), 0);
    assert.equal(ternarySearch([1, 3, 2]), 1);
  });
  it('finds the peak of rise-then-fall arrays', () => {
    assert.equal(ternarySearch([1, 3, 5, 7, 6, 2]), 3);
    assert.equal(ternarySearch([-5, -3, -1, -2]), 2);
  });
  it('accepts strictly monotone arrays (one side empty)', () => {
    assert.equal(ternarySearch([1, 2, 3, 4, 5, 6, 7]), 6);
    assert.equal(ternarySearch([7, 6, 5, 4, 3, 2, 1]), 0);
  });
  it('finds every possible peak position in a long unimodal array', () => {
    for (let n = 1; n <= 40; n += 1) {
      for (let peak = 0; peak < n; peak += 1) {
        const a = Array.from({ length: n }, (_, i) => (i <= peak ? i : 2 * peak - i));
        assert.equal(ternarySearch(a), peak, `n ${n}, peak ${peak}`);
      }
    }
  });
  it('documents the plateau limitation: may return a non-maximum', () => {
    assert.equal(ternarySearch([0, 0, 0, 0, 0, 0, 0, 9, 0]), 0);
  });
});
