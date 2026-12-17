// Unit tests for algorithms/twopointers/containerwithmostwater.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { maxArea } from '../../../../../algorithms/twopointers/containerwithmostwater/container-with-most-water.js';

describe('maxArea', () => {
  it('finds the largest container', () => {
    assert.equal(maxArea([1, 8, 6, 2, 5, 4, 8, 3, 7]), 49);
    assert.equal(maxArea([2]), 0);
    assert.equal(maxArea([]), 0);
  });
});
