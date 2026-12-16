// Unit tests for algorithms/twopointers.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  pairSum, removeDuplicates, isPalindrome, maxArea, mergeSortedArrays,
} from '../../algorithms/twopointers/two-pointers.js';

describe('pairSum', () => {
  it('finds a pair or returns []', () => {
    assert.deepEqual(pairSum([1, 2, 4, 7, 11, 15], 15), [2, 4]);
    assert.deepEqual(pairSum([1, 2, 3], 7), []);
    assert.deepEqual(pairSum([], 0), []);
    assert.deepEqual(pairSum([5], 10), []); // one element cannot pair with itself
  });
});

describe('removeDuplicates', () => {
  it('returns a new de-duplicated array', () => {
    const input = Object.freeze([0, 0, 1, 1, 1, 2]);
    assert.deepEqual(removeDuplicates(input), [0, 1, 2]);
    assert.deepEqual(removeDuplicates([]), []);
  });
});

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

describe('maxArea', () => {
  it('finds the largest container', () => {
    assert.equal(maxArea([1, 8, 6, 2, 5, 4, 8, 3, 7]), 49);
    assert.equal(maxArea([2]), 0);
    assert.equal(maxArea([]), 0);
  });
});

describe('mergeSortedArrays', () => {
  it('merges two sorted arrays', () => {
    assert.deepEqual(mergeSortedArrays([1, 4, 9], [2, 3, 10, 11]), [1, 2, 3, 4, 9, 10, 11]);
    assert.deepEqual(mergeSortedArrays([], [1]), [1]);
  });
});
