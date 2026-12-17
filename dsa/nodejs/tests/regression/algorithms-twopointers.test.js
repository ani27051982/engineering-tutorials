// Regression: fixtures/regression/algorithms/twopointers.json.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { pairSum } from '../../algorithms/twopointers/pairsum/pair-sum.js';
import { removeDuplicates } from '../../algorithms/twopointers/removeduplicates/remove-duplicates.js';
import { isPalindrome } from '../../algorithms/twopointers/validpalindrome/valid-palindrome.js';
import { maxArea } from '../../algorithms/twopointers/containerwithmostwater/container-with-most-water.js';

const fixture = loadFixture('algorithms/twopointers.json');

describe('fixture algorithms/twopointers.json', () => {
  for (const c of fixture.pair_sum) {
    it(`pair_sum(${JSON.stringify(c.array)}, ${c.target})`, () => assert.deepEqual(pairSum(c.array, c.target), c.expected));
  }
  for (const c of fixture.remove_duplicates) {
    it(`remove_duplicates(${JSON.stringify(c.array)})`, () => assert.deepEqual(removeDuplicates(c.array), c.expected));
  }
  for (const c of fixture.is_palindrome) {
    it(`is_palindrome(${JSON.stringify(c.text)})`, () => assert.equal(isPalindrome(c.text), c.expected));
  }
  for (const c of fixture.max_area) {
    it(`max_area(${JSON.stringify(c.heights)})`, () => assert.equal(maxArea(c.heights), c.expected));
  }
});
