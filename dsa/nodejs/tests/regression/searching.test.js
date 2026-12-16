// Regression: fixtures/regression/searching.json (binary_search is LEFTMOST, lower_bound).
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { binarySearch, lowerBound, linearSearch } from '../../algorithms/searching/searching.js';

describe('fixture searching.json', () => {
  for (const c of loadFixture('searching').cases) {
    it(c.name, () => {
      assert.equal(binarySearch(c.array, c.target), c.binary_search);
      assert.equal(lowerBound(c.array, c.target), c.lower_bound);
      // On sorted input the first linear match is also the leftmost one.
      assert.equal(linearSearch(c.array, c.target), c.binary_search);
    });
  }
});
