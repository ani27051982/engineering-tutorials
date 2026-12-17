// Unit tests for algorithms/stringmatching/manacher.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { manacher } from '../../../../../algorithms/stringmatching/manacher/manacher.js';

describe('manacher', () => {
  it('returns "" for "" and the character for one character', () => {
    assert.equal(manacher(''), '');
    assert.equal(manacher('z'), 'z');
  });
  it('finds odd and even palindromes', () => {
    assert.equal(manacher('babad'), 'bab');
    assert.equal(manacher('cbbd'), 'bb');
    assert.equal(manacher('forgeeksskeegfor'), 'geeksskeeg');
  });
  it('returns the whole string when it is a palindrome', () => assert.equal(manacher('racecar'), 'racecar'));
  it('returns the first character when nothing longer exists', () => assert.equal(manacher('abc'), 'a'));
  it('treats "#" in the input as an ordinary character', () => assert.equal(manacher('a#b#a'), 'a#b#a'));
  it('is case-sensitive', () => assert.equal(manacher('Aba'), 'A'));
});
