// Integration: connected components equal the vertex sets BFS and DFS reach; an undirected
// multigraph has a cycle exactly when it has more edges than a spanning forest
// (E > V - components); a bipartite colouring really 2-colours every edge.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { connectedComponents } from '../../algorithms/graphtraversal/connectedcomponents/connected-components.js';
import { hasCycle } from '../../algorithms/graphtraversal/cycledetection/has-cycle.js';
import { bipartiteColoring, isBipartite } from '../../algorithms/graphtraversal/bipartitecheck/bipartite-check.js';
import { bfs } from '../../algorithms/graphtraversal/bfs/bfs.js';
import { dfs } from '../../algorithms/graphtraversal/dfs/dfs.js';
import { mulberry32, randomInt } from '../helpers/random.js';
import { coreRandomEdges } from '../helpers/core-random-graph.js';

/** @param {number[]} xs @returns {number[]} */
const ascending = (xs) => [...xs].sort((a, b) => a - b);

describe('graph traversal lessons agree', () => {
  const random = mulberry32(404);
  const graphs = Array.from({ length: 80 }, () => {
    const n = randomInt(random, 1, 12);
    return { n, edges: coreRandomEdges(random, n, randomInt(random, 0, 14), 1, 1) };
  });

  it('each component is exactly what BFS and DFS reach from its smallest vertex', () => {
    for (const { n, edges } of graphs) {
      for (const component of connectedComponents(n, edges)) {
        assert.deepEqual(ascending(bfs(n, edges, false, component[0])), component);
        assert.deepEqual(ascending(dfs(n, edges, false, component[0])), component);
      }
    }
  });

  it('undirected cycle iff E > V - components', () => {
    for (const { n, edges } of graphs) {
      const components = connectedComponents(n, edges).length;
      assert.equal(hasCycle(n, edges, false), edges.length > n - components, JSON.stringify({ n, edges }));
    }
  });

  it('a returned colouring is proper; an empty one means a cycle exists', () => {
    for (const { n, edges } of graphs) {
      const colouring = bipartiteColoring(n, edges);
      if (isBipartite(n, edges)) {
        assert.equal(colouring.length, n);
        for (const [u, v] of edges) assert.notEqual(colouring[u], colouring[v]);
      } else {
        assert.deepEqual(colouring, []);
        assert.ok(hasCycle(n, edges, false), 'a non-bipartite graph always has an (odd) cycle');
      }
    }
  });
});
