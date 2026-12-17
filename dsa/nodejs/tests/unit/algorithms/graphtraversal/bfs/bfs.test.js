// Unit tests for algorithms/graphtraversal/bfs (ported from the old Graph#bfs tests).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { bfs } from '../../../../../algorithms/graphtraversal/bfs/bfs.js';

const TREE = [[0, 1], [0, 2], [1, 3], [1, 4], [2, 5]];

describe('bfs', () => {
  it('visits level by level', () => {
    assert.deepEqual(bfs(6, TREE, false, 0), [0, 1, 2, 3, 4, 5]);
  });
  it('only reaches the source component', () => {
    assert.deepEqual(bfs(3, [[0, 1]], false, 2), [2]);
  });
  it('follows edge direction when directed', () => {
    assert.deepEqual(bfs(3, [[1, 0], [1, 2]], true, 0), [0]);
    assert.deepEqual(bfs(3, [[1, 0], [1, 2]], false, 0), [0, 1, 2]);
  });
  it('rejects an out-of-range source or edge', () => {
    assert.throws(() => bfs(2, [[0, 1]], false, -1), RangeError);
    assert.throws(() => bfs(2, [[0, 2]], false, 0), RangeError);
  });
});
