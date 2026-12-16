// Integration 3: BFS (built on the tutorial Queue), DFS and Dijkstra agree on reachability.
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { Graph, UNREACHABLE } from '../../algorithms/graph/graph.js';
import { mergeSort } from '../../algorithms/sorting/sorting.js';
import { mulberry32, randomInt } from '../helpers/random.js';

/**
 * Random graph with `n` vertices and `edges` edges (self-loops and parallel edges allowed).
 * @param {() => number} random seeded generator
 * @param {number} n vertex count
 * @param {number} edges edge count
 * @param {boolean} directed
 * @returns {Graph}
 */
function randomGraph(random, n, edges, directed) {
  const g = new Graph(n, directed);
  for (let e = 0; e < edges; e += 1) g.addEdge(randomInt(random, 0, n - 1), randomInt(random, 0, n - 1), randomInt(random, 0, 9));
  return g;
}

describe('graph traversals agree', () => {
  const random = mulberry32(2024);
  const graphs = [];
  for (let i = 0; i < 30; i += 1) graphs.push(randomGraph(random, randomInt(random, 1, 12), randomInt(random, 0, 15), i % 2 === 0));

  it('BFS and DFS reach the same vertices, matching dijkstra distance != -1', () => {
    for (const g of graphs) {
      for (let source = 0; source < g.vertexCount(); source += 1) {
        const viaBfs = mergeSort(g.bfs(source));
        const viaDfs = mergeSort(g.dfs(source));
        // Vertex ids whose distance is not UNREACHABLE (already ascending).
        const viaDijkstra = g.dijkstra(source).flatMap((d, v) => (d === UNREACHABLE ? [] : [v]));
        assert.deepEqual(viaBfs, viaDfs);
        assert.deepEqual(viaBfs, viaDijkstra);
        assert.ok(viaBfs.includes(source), 'the source always reaches itself');
      }
    }
  });

  it('BFS order is non-decreasing in hop count (unit weights)', () => {
    const g = Graph.fromEdges(7, [[0, 1], [0, 2], [1, 3], [2, 4], [4, 5], [5, 6]]);
    const hops = g.dijkstra(0); // all weights are 1, so distance == hop count
    const order = g.bfs(0);
    for (let i = 1; i < order.length; i += 1) assert.ok(hops[order[i - 1]] <= hops[order[i]]);
  });
});
