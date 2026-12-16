// Regression: fixtures/regression/twopointers.json.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import {
  pairSum, removeDuplicates, isPalindrome, maxArea,
} from '../../algorithms/twopointers/two-pointers.js';

const fixture = loadFixture('twopointers');

describe('fixture twopointers.json', () => {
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
