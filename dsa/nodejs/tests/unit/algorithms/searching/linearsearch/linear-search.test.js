// Unit tests for algorithms/searching/linearsearch.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { linearSearch } from '../../../../../algorithms/searching/linearsearch/linear-search.js';

describe('linearSearch', () => {
  it('finds the first match in unsorted data', () => {
    assert.equal(linearSearch([4, 2, 9, 2], 2), 1);
    assert.equal(linearSearch([4, 2, 9], 7), -1);
    assert.equal(linearSearch([], 1), -1);
  });
});
