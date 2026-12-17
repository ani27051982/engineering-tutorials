// Unit tests for algorithms/slidingwindow/longestsubstringwithoutrepeats.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { longestSubstringWithoutRepeats } from '../../../../../algorithms/slidingwindow/longestsubstringwithoutrepeats/longest-substring-without-repeats.js';

describe('longestSubstringWithoutRepeats', () => {
  it('returns "" for ""', () => assert.equal(longestSubstringWithoutRepeats(''), ''));
  it('solves the classic examples', () => {
    assert.equal(longestSubstringWithoutRepeats('abcabcbb'), 'abc');
    assert.equal(longestSubstringWithoutRepeats('bbbbb'), 'b');
    assert.equal(longestSubstringWithoutRepeats('pwwkew'), 'wke');
  });
  it('returns the whole string when it has no repeats', () => assert.equal(longestSubstringWithoutRepeats('abcdef'), 'abcdef'));
  it('never moves the window start backwards', () => {
    assert.equal(longestSubstringWithoutRepeats('abba'), 'ab');
    assert.equal(longestSubstringWithoutRepeats('tmmzuxt'), 'mzuxt');
  });
  it('is case-sensitive and handles spaces and symbols', () => {
    assert.equal(longestSubstringWithoutRepeats('aA'), 'aA');
    assert.equal(longestSubstringWithoutRepeats('a b!a'), 'a b!');
  });
});
