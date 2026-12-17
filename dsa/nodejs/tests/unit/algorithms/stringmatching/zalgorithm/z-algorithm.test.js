// Unit tests for algorithms/stringmatching/zalgorithm.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { zArray, zSearch } from '../../../../../algorithms/stringmatching/zalgorithm/z-algorithm.js';

describe('zArray', () => {
  it('returns [] for "" and [1] for one character', () => {
    assert.deepEqual(zArray(''), []);
    assert.deepEqual(zArray('q'), [1]);
  });
  it('sets z[0] to the length and computes prefix matches', () => {
    assert.deepEqual(zArray('aabxaab'), [7, 1, 0, 0, 3, 1, 0]);
    assert.deepEqual(zArray('aaaaa'), [5, 4, 3, 2, 1]);
    assert.deepEqual(zArray('abacaba'), [7, 0, 1, 0, 3, 0, 1]);
  });
});

describe('zSearch', () => {
  it('finds a single match', () => assert.deepEqual(zSearch('ABABDABACDABABCABAB', 'ABABCABAB'), [10]));
  it('finds overlapping matches', () => assert.deepEqual(zSearch('aaaa', 'aa'), [0, 1, 2]));
  it('works with any character in the text (no separator)', () => assert.deepEqual(zSearch('#$#$', '#$'), [0, 2]));
  it('returns [] for a pattern longer than the text', () => assert.deepEqual(zSearch('ab', 'abc'), []));
  it('throws RangeError on an empty pattern', () => assert.throws(() => zSearch('abc', ''), RangeError));
});
