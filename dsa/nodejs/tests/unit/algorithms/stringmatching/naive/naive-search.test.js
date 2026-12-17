// Unit tests for algorithms/stringmatching/naive.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { naiveSearch } from '../../../../../algorithms/stringmatching/naive/naive-search.js';

describe('naiveSearch', () => {
  it('finds a single match', () => assert.deepEqual(naiveSearch('ABABDABACDABABCABAB', 'ABABCABAB'), [10]));
  it('finds overlapping matches', () => assert.deepEqual(naiveSearch('aaaa', 'aa'), [0, 1, 2]));
  it('matches at the start, the end and the whole text', () => {
    assert.deepEqual(naiveSearch('abxab', 'ab'), [0, 3]);
    assert.deepEqual(naiveSearch('abc', 'abc'), [0]);
  });
  it('returns [] for no match, an empty text, or a pattern longer than the text', () => {
    assert.deepEqual(naiveSearch('abc', 'd'), []);
    assert.deepEqual(naiveSearch('', 'a'), []);
    assert.deepEqual(naiveSearch('ab', 'abc'), []);
  });
  it('is case-sensitive', () => assert.deepEqual(naiveSearch('aAa', 'A'), [1]));
  it('throws RangeError on an empty pattern', () => assert.throws(() => naiveSearch('abc', ''), RangeError));
});
