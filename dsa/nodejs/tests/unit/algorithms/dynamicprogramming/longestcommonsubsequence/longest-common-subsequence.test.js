// Unit tests for algorithms/dynamicprogramming/longestcommonsubsequence.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { lcs } from '../../../../../algorithms/dynamicprogramming/longestcommonsubsequence/longest-common-subsequence.js';

describe('lcs', () => {
  it('computes subsequence length', () => {
    assert.equal(lcs('abcde', 'ace'), 3);
    assert.equal(lcs('abc', 'def'), 0);
    assert.equal(lcs('', 'abc'), 0);
  });
});
