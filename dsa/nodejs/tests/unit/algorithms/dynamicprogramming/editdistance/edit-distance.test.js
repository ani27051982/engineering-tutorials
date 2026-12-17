// Unit tests for algorithms/dynamicprogramming/editdistance.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { editDistance } from '../../../../../algorithms/dynamicprogramming/editdistance/edit-distance.js';

describe('editDistance', () => {
  it('is 0 for equal strings, including two empty ones', () => {
    assert.equal(editDistance('', ''), 0);
    assert.equal(editDistance('same', 'same'), 0);
  });
  it('equals the other length when one string is empty', () => {
    assert.equal(editDistance('', 'abc'), 3);
    assert.equal(editDistance('abc', ''), 3);
  });
  it('solves classic examples', () => {
    assert.equal(editDistance('kitten', 'sitting'), 3);
    assert.equal(editDistance('horse', 'ros'), 3);
    assert.equal(editDistance('intention', 'execution'), 5);
  });
  it('counts one substitution as 1 and is case-sensitive', () => {
    assert.equal(editDistance('a', 'b'), 1);
    assert.equal(editDistance('A', 'a'), 1);
  });
  it('has no transposition shortcut', () => assert.equal(editDistance('ab', 'ba'), 2));
  it('is symmetric', () => assert.equal(editDistance('sunday', 'saturday'), editDistance('saturday', 'sunday')));
});
