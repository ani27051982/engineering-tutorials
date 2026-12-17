// Unit tests for algorithms/minimumspanningtree/kruskal.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { kruskal } from '../../../../../algorithms/minimumspanningtree/kruskal/kruskal.js';

describe('kruskal', () => {
  it('builds the classic MST in acceptance order', () => {
    const edges = [[0, 1, 2], [0, 3, 6], [1, 2, 3], [1, 3, 8], [1, 4, 5], [2, 4, 7], [3, 4, 9]];
    assert.deepEqual(kruskal(5, edges), [[0, 1, 2], [1, 2, 3], [1, 4, 5], [0, 3, 6]]);
  });
  it('keeps input order on equal weights (stable sort) and orientation as given', () => {
    assert.deepEqual(kruskal(3, [[2, 1, 1], [1, 0, 1], [0, 2, 1]]), [[2, 1, 1], [1, 0, 1]]);
  });
  it('fills in a missing weight as 1', () => {
    assert.deepEqual(kruskal(2, [[1, 0]]), [[1, 0, 1]]);
  });
  it('returns a forest for a disconnected graph and [] for no edges', () => {
    assert.deepEqual(kruskal(4, [[0, 1, 3], [2, 3, 1]]), [[2, 3, 1], [0, 1, 3]]);
    assert.deepEqual(kruskal(3, []), []);
    assert.deepEqual(kruskal(0, []), []);
  });
  it('never takes a self-loop and keeps the cheapest parallel edge', () => {
    assert.deepEqual(kruskal(2, [[0, 0, -9], [0, 1, 5], [1, 0, 2]]), [[1, 0, 2]]);
  });
  it('handles negative weights', () => {
    assert.deepEqual(kruskal(3, [[0, 1, -1], [1, 2, -2], [0, 2, 0]]), [[1, 2, -2], [0, 1, -1]]);
  });
  it('does not mutate the input edges', () => {
    const edges = [[1, 0], [0, 1, 3]];
    kruskal(2, edges);
    assert.deepEqual(edges, [[1, 0], [0, 1, 3]]);
  });
  it('rejects bad input', () => {
    assert.throws(() => kruskal(2, [[0, 2, 1]]), RangeError);
    assert.throws(() => kruskal(-1, []), RangeError);
  });
});
