// Regression: fixtures/regression/algorithms/searching.json (binary_search is LEFTMOST, lower_bound).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { loadFixture } from '../helpers/fixtures.js';
import { binarySearch, lowerBound } from '../../algorithms/searching/binarysearch/binary-search.js';
import { linearSearch } from '../../algorithms/searching/linearsearch/linear-search.js';

describe('fixture algorithms/searching.json', () => {
  for (const c of loadFixture('algorithms/searching.json').cases) {
    it(c.name, () => {
      assert.equal(binarySearch(c.array, c.target), c.binary_search);
      assert.equal(lowerBound(c.array, c.target), c.lower_bound);
      // On sorted input the first linear match is also the leftmost one.
      assert.equal(linearSearch(c.array, c.target), c.binary_search);
    });
  }
});
