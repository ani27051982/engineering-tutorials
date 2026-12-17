// Unit tests for algorithms/graphordering/topologicalsortdfs.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { topologicalSortDfs } from '../../../../../algorithms/graphordering/topologicalsortdfs/topological-sort-dfs.js';

describe('topologicalSortDfs', () => {
  it('returns reverse finish order (course schedule)', () => {
    assert.deepEqual(topologicalSortDfs(6, [[5, 2], [5, 0], [4, 0], [4, 1], [2, 3], [3, 1]]), [5, 4, 2, 3, 1, 0]);
  });
  it('orders a chain and reverses the vertices when there are no edges', () => {
    assert.deepEqual(topologicalSortDfs(4, [[0, 1], [1, 2], [2, 3]]), [0, 1, 2, 3]);
    assert.deepEqual(topologicalSortDfs(3, []), [2, 1, 0]);
  });
  it('accepts a diamond and parallel edges', () => {
    assert.deepEqual(topologicalSortDfs(4, [[0, 1], [0, 2], [1, 3], [2, 3]]), [0, 2, 1, 3]);
    assert.deepEqual(topologicalSortDfs(2, [[0, 1], [0, 1]]), [0, 1]);
  });
  it('returns [] on a cycle, a self-loop, or an empty graph', () => {
    assert.deepEqual(topologicalSortDfs(3, [[0, 1], [1, 2], [2, 0]]), []);
    assert.deepEqual(topologicalSortDfs(2, [[1, 1]]), []);
    assert.deepEqual(topologicalSortDfs(0, []), []);
  });
  it('rejects bad input', () => {
    assert.throws(() => topologicalSortDfs(2, [[0, 2]]), RangeError);
    assert.throws(() => topologicalSortDfs(-1, []), RangeError);
  });
});
