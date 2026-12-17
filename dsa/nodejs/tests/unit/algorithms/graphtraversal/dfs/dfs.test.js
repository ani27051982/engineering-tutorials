// Unit tests for algorithms/graphtraversal/dfs (ported from the old Graph#dfs tests).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { dfs } from '../../../../../algorithms/graphtraversal/dfs/dfs.js';

const TREE = [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5]];

describe('dfs', () => {
  it('goes deep first, in adjacency order', () => {
    assert.deepEqual(dfs(6, TREE, false, 0), [0, 1, 3, 4, 2, 5]);
  });
  it('only reaches the source component', () => {
    assert.deepEqual(dfs(3, [[0, 1]], false, 0), [0, 1]);
  });
  it('rejects an out-of-range source', () => {
    assert.throws(() => dfs(2, [], true, 2), RangeError);
  });
});
