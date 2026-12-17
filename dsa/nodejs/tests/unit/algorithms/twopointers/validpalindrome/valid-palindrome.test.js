// Unit tests for algorithms/twopointers/validpalindrome.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { isPalindrome } from '../../../../../algorithms/twopointers/validpalindrome/valid-palindrome.js';

describe('isPalindrome', () => {
  it('ignores case and non-alphanumerics', () => {
    assert.equal(isPalindrome('A man, a plan, a canal: Panama'), true);
    assert.equal(isPalindrome('race a car'), false);
    assert.equal(isPalindrome(''), true);
    assert.equal(isPalindrome(' '), true);
  });
  it('counts only ASCII alphanumerics', () => {
    assert.equal(isPalindrome('abéba'), true); // é is skipped
    assert.equal(isPalindrome('1a2'), false);
  });
});
