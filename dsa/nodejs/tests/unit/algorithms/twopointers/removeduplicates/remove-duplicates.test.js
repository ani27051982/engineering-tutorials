// Unit tests for algorithms/twopointers/removeduplicates.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { removeDuplicates } from '../../../../../algorithms/twopointers/removeduplicates/remove-duplicates.js';

describe('removeDuplicates', () => {
  it('returns a new de-duplicated array', () => {
    const input = Object.freeze([0, 0, 1, 1, 1, 2]);
    assert.deepEqual(removeDuplicates(input), [0, 1, 2]);
    assert.deepEqual(removeDuplicates([]), []);
  });
});
