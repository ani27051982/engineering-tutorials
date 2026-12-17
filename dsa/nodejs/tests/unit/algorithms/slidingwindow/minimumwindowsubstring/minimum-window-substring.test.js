// Unit tests for algorithms/slidingwindow/minimumwindowsubstring.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { minimumWindowSubstring } from '../../../../../algorithms/slidingwindow/minimumwindowsubstring/minimum-window-substring.js';

describe('minimumWindowSubstring', () => {
  it('solves the classic example', () => assert.equal(minimumWindowSubstring('ADOBECODEBANC', 'ABC'), 'BANC'));
  it('returns "" for an empty t, an empty s or no valid window', () => {
    assert.equal(minimumWindowSubstring('abc', ''), '');
    assert.equal(minimumWindowSubstring('', 'a'), '');
    assert.equal(minimumWindowSubstring('abc', 'd'), '');
  });
  it('respects multiplicity', () => {
    assert.equal(minimumWindowSubstring('a', 'aa'), '');
    assert.equal(minimumWindowSubstring('aa', 'aa'), 'aa');
  });
  it('returns the leftmost of equally short windows', () => assert.equal(minimumWindowSubstring('abab', 'ab'), 'ab'));
  it('returns the whole string when it is the only window', () => assert.equal(minimumWindowSubstring('xyz', 'zyx'), 'xyz'));
  it('is case-sensitive', () => assert.equal(minimumWindowSubstring('aAbB', 'ab'), 'aAb'));
});
