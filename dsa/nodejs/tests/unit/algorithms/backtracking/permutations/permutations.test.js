// Unit tests for algorithms/backtracking/permutations.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { permutations } from '../../../../../algorithms/backtracking/permutations/permutations.js';

describe('permutations', () => {
  it('returns [[]] for no items and [[x]] for one', () => {
    assert.deepEqual(permutations([]), [[]]);
    assert.deepEqual(permutations([7]), [[7]]);
  });
  it('lists sorted distinct input in lexicographic order', () => {
    assert.deepEqual(permutations([1, 2, 3]), [[1, 2, 3], [1, 3, 2], [2, 1, 3], [2, 3, 1], [3, 1, 2], [3, 2, 1]]);
  });
  it('follows the input positions, not the values', () => {
    assert.deepEqual(permutations([3, 1, 2]).slice(0, 3), [[3, 1, 2], [3, 2, 1], [1, 3, 2]]);
  });
  it('does not merge duplicates', () => assert.equal(permutations([1, 1, 2]).length, 6));
  it('produces n! distinct index arrangements', () => {
    const result = permutations([0, 1, 2, 3, 4]);
    assert.equal(result.length, 120);
    assert.equal(new Set(result.map((p) => p.join())).size, 120);
  });
  it('works on any element type and does not mutate the input', () => {
    const items = Object.freeze(['a', 'b']);
    assert.deepEqual(permutations(items), [['a', 'b'], ['b', 'a']]);
  });
});
