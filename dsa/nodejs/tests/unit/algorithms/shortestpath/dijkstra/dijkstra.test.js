// Unit tests for algorithms/shortestpath/dijkstra (ported from the old Graph#dijkstra tests).
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { dijkstra } from '../../../../../algorithms/shortestpath/dijkstra/dijkstra.js';
import { UNREACHABLE } from '../../../../../algorithms/graphutil/adjacency.js';

describe('dijkstra', () => {
  it('finds shortest weighted distances and -1 for unreachable', () => {
    const edges = [[0, 1, 4], [0, 2, 1], [2, 1, 2], [1, 3, 1]];
    assert.deepEqual(dijkstra(5, edges, true, 0), [0, 3, 1, 4, UNREACHABLE]);
  });
  it('uses weight 1 for two-element edges and goes both ways when undirected', () => {
    assert.deepEqual(dijkstra(3, [[0, 1], [1, 2]], false, 2), [2, 1, 0]);
  });
  it('refuses negative weights', () => {
    assert.throws(() => dijkstra(2, [[0, 1, -1]], true, 0), RangeError);
  });
  it('rejects an out-of-range source', () => {
    assert.throws(() => dijkstra(2, [], true, 5), RangeError);
  });
});
