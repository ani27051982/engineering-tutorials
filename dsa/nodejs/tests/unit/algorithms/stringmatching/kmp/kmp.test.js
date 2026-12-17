// Unit tests for algorithms/stringmatching/kmp.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { prefixFunction, kmpSearch } from '../../../../../algorithms/stringmatching/kmp/kmp.js';

describe('prefixFunction', () => {
  it('returns [] for "" and [0] for one character', () => {
    assert.deepEqual(prefixFunction(''), []);
    assert.deepEqual(prefixFunction('x'), [0]);
  });
  it('computes borders', () => {
    assert.deepEqual(prefixFunction('aabaaab'), [0, 1, 0, 1, 2, 2, 3]);
    assert.deepEqual(prefixFunction('abcd'), [0, 0, 0, 0]);
    assert.deepEqual(prefixFunction('aaaa'), [0, 1, 2, 3]);
    assert.deepEqual(prefixFunction('ABABCABAB'), [0, 0, 1, 2, 0, 1, 2, 3, 4]);
  });
});

describe('kmpSearch', () => {
  it('finds a single match', () => assert.deepEqual(kmpSearch('ABABDABACDABABCABAB', 'ABABCABAB'), [10]));
  it('finds overlapping and self-overlapping matches', () => {
    assert.deepEqual(kmpSearch('aaaa', 'aa'), [0, 1, 2]);
    assert.deepEqual(kmpSearch('abababab', 'abab'), [0, 2, 4]);
  });
  it('returns [] for no match or a pattern longer than the text', () => {
    assert.deepEqual(kmpSearch('abc', 'abd'), []);
    assert.deepEqual(kmpSearch('a', 'aa'), []);
  });
  it('throws RangeError on an empty pattern', () => assert.throws(() => kmpSearch('abc', ''), RangeError));
});
