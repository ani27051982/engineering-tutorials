// DS integration: union-find groups equal the connected components found by BFS
// over the same edges, held in the adjacency-list and adjacency-matrix graphs.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { DisjointSet } from '../../datastructures/disjointset/disjoint-set.js';
import { AdjacencyListGraph } from '../../datastructures/graph/adjacency-list-graph.js';
import { AdjacencyMatrixGraph } from '../../datastructures/graph/adjacency-matrix-graph.js';
import { bfs } from '../../algorithms/graphtraversal/bfs/bfs.js';
import { mulberry32, randomInt } from '../helpers/random.js';

/** Components as ascending lists ordered by smallest vertex, via repeated BFS. */
function componentsByBfs(n, edges) {
  const seen = new Array(n).fill(false);
  const components = [];
  for (let start = 0; start < n; start += 1) {
    if (seen[start]) continue;
    const component = bfs(n, edges, false, start).sort((a, b) => a - b);
    for (const v of component) seen[v] = true;
    components.push(component);
  }
  return components;
}

describe('DS disjoint set + graph + BFS', () => {
  it('groups() equals BFS components; both graph types hold the same edges', () => {
    const random = mulberry32(606);
    for (let round = 0; round < 40; round += 1) {
      const n = randomInt(random, 1, 25);
      const sets = new DisjointSet(n);
      const list = new AdjacencyListGraph(n, false);
      const matrix = new AdjacencyMatrixGraph(n, false);
      const edgeCount = randomInt(random, 0, n);
      for (let e = 0; e < edgeCount; e += 1) {
        const u = randomInt(random, 0, n - 1);
        const v = randomInt(random, 0, n - 1);
        if (u === v) continue;
        const added = list.addEdge(u, v);
        assert.equal(matrix.addEdge(u, v), added);
        const merged = sets.union(u, v);
        if (merged) assert.equal(added, true, 'a merging edge cannot be a duplicate');
      }
      const edges = list.edges();
      assert.deepEqual(matrix.edges(), edges);
      const components = componentsByBfs(n, edges);
      assert.deepEqual(sets.groups(), components);
      assert.equal(sets.count(), components.length);
      for (const component of components) {
        for (const v of component) assert.equal(sets.sizeOf(v), component.length);
      }
    }
  });
});
