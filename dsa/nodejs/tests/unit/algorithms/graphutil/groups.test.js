// Unit tests for algorithms/graphutil/groups (result normalisers).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { normaliseGroups, normaliseEdges } from '../../../../algorithms/graphutil/groups.js';

describe('normaliseGroups', () => {
  it('sorts each group and orders groups by their smallest member', () => {
    assert.deepEqual(normaliseGroups([[5, 3], [2, 0, 1], [4]]), [[0, 1, 2], [3, 5], [4]]);
    assert.deepEqual(normaliseGroups([]), []);
  });
  it('sorts numerically, not as strings, and does not mutate the input', () => {
    const input = [[10, 9]];
    assert.deepEqual(normaliseGroups(input), [[9, 10]]);
    assert.deepEqual(input, [[10, 9]]);
  });
});

describe('normaliseEdges', () => {
  it('orients each edge low-high and sorts lexicographically', () => {
    assert.deepEqual(normaliseEdges([[3, 1, 5], [0, 2, 1], [1, 0, 7]]), [[0, 1, 7], [0, 2, 1], [1, 3, 5]]);
  });
  it('breaks ties on the weight', () => {
    assert.deepEqual(normaliseEdges([[0, 1, 4], [1, 0, -2]]), [[0, 1, -2], [0, 1, 4]]);
  });
});
