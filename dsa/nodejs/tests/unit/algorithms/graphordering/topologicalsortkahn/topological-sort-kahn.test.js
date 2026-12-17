// Unit tests for algorithms/graphordering/topologicalsortkahn
// (ported from the old Graph#topologicalSort tests).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { topologicalSortKahn } from '../../../../../algorithms/graphordering/topologicalsortkahn/topological-sort-kahn.js';

describe('topologicalSortKahn', () => {
  it('orders a DAG with Kahn and a FIFO queue', () => {
    const edges = [[5, 2], [5, 0], [4, 0], [4, 1], [2, 3], [3, 1]];
    assert.deepEqual(topologicalSortKahn(6, edges), [4, 5, 2, 0, 3, 1]);
  });
  it('returns [] on a cycle', () => {
    assert.deepEqual(topologicalSortKahn(2, [[0, 1], [1, 0]]), []);
    assert.deepEqual(topologicalSortKahn(1, [[0, 0]]), []);
  });
  it('always reads edges as directed (replaces the old "rejects undirected graphs" test)', () => {
    assert.deepEqual(topologicalSortKahn(2, [[1, 0]]), [1, 0]);
    assert.deepEqual(topologicalSortKahn(3, []), [0, 1, 2]);
  });
  it('rejects out-of-range vertices', () => {
    assert.throws(() => topologicalSortKahn(2, [[0, 2]]), RangeError);
  });
});
