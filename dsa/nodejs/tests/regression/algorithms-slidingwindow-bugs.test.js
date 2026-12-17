// Named regression tests for the sliding-window lessons. The test name says which bug; the
// comment says what the broken version did.
//
// Author: Animesh Kumar Dubey
import { it } from 'node:test';
import assert from 'node:assert/strict';
import { maxSumSubarray } from '../../algorithms/slidingwindow/maxsumsubarray/max-sum-subarray.js';
import { longestSubstringWithoutRepeats } from '../../algorithms/slidingwindow/longestsubstringwithoutrepeats/longest-substring-without-repeats.js';
import { minimumWindowSubstring } from '../../algorithms/slidingwindow/minimumwindowsubstring/minimum-window-substring.js';

it('maxSumSubarray starts from the first window, not 0 (all negative)', () => {
  // Broken version: best = 0 returned 0, which is no window's sum.
  assert.equal(maxSumSubarray([-8, -7, -9, -10], 1), -7);
  assert.equal(maxSumSubarray([-3, -4, -1, -2], 2), -3);
});

it('maxSumSubarray includes the last window', () => {
  // Broken version: loop bound n - 1 skipped the window ending at the last element.
  assert.equal(maxSumSubarray([1, 1, 1, 9], 2), 10);
});

it('longestSubstringWithoutRepeats never moves start backwards ("abba")', () => {
  // Broken version: start = last[ch] + 1 without `>= start` gave "bba".
  assert.equal(longestSubstringWithoutRepeats('abba'), 'ab');
});

it('longestSubstringWithoutRepeats keeps the leftmost window on ties', () => {
  // Broken version: `>=` returned the last of the equally long windows ("kew", "cab").
  assert.equal(longestSubstringWithoutRepeats('pwwkew'), 'wke');
  assert.equal(longestSubstringWithoutRepeats('abcab'), 'abc');
});

it('minimumWindowSubstring respects multiplicity', () => {
  // Broken version: a set of needed characters accepted "a" for t = "aa".
  assert.equal(minimumWindowSubstring('a', 'aa'), '');
  assert.equal(minimumWindowSubstring('baab', 'aab'), 'baa');
});

it('minimumWindowSubstring is case-sensitive', () => {
  // Broken version: case folding returned "aA".
  assert.equal(minimumWindowSubstring('aAbB', 'ab'), 'aAb');
});
