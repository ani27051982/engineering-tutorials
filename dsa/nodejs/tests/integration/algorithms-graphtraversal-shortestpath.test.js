// Integration 3: BFS (built on the tutorial Queue), DFS and Dijkstra agree on reachability.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { bfs } from '../../algorithms/graphtraversal/bfs/bfs.js';
import { dfs } from '../../algorithms/graphtraversal/dfs/dfs.js';
import { dijkstra } from '../../algorithms/shortestpath/dijkstra/dijkstra.js';
import { UNREACHABLE } from '../../algorithms/graphutil/adjacency.js';
import { mergeSort } from '../../algorithms/sorting/mergesort/merge-sort.js';
import { mulberry32, randomInt } from '../helpers/random.js';

/**
 * Random graph as plain inputs (self-loops and parallel edges allowed).
 * @param {() => number} random seeded generator
 * @param {number} n vertex count
 * @param {number} edgeCount
 * @param {boolean} directed
 * @returns {{ n: number, edges: number[][], directed: boolean }}
 */
function randomGraph(random, n, edgeCount, directed) {
  const edges = Array.from({ length: edgeCount }, () => [
    randomInt(random, 0, n - 1), randomInt(random, 0, n - 1), randomInt(random, 0, 9),
  ]);
  return { n, edges, directed };
}

describe('graph traversals agree', () => {
  const random = mulberry32(2024);
  const graphs = [];
  for (let i = 0; i < 30; i += 1) graphs.push(randomGraph(random, randomInt(random, 1, 12), randomInt(random, 0, 15), i % 2 === 0));

  it('BFS and DFS reach the same vertices, matching dijkstra distance != -1', () => {
    for (const { n, edges, directed } of graphs) {
      for (let source = 0; source < n; source += 1) {
        const viaBfs = mergeSort(bfs(n, edges, directed, source));
        const viaDfs = mergeSort(dfs(n, edges, directed, source));
        // Vertex ids whose distance is not UNREACHABLE (already ascending).
        const viaDijkstra = dijkstra(n, edges, directed, source).flatMap((d, v) => (d === UNREACHABLE ? [] : [v]));
        assert.deepEqual(viaBfs, viaDfs);
        assert.deepEqual(viaBfs, viaDijkstra);
        assert.ok(viaBfs.includes(source), 'the source always reaches itself');
      }
    }
  });

  it('BFS order is non-decreasing in hop count (unit weights)', () => {
    const edges = [[0, 1], [0, 2], [1, 3], [2, 4], [4, 5], [5, 6]];
    const hops = dijkstra(7, edges, false, 0); // all weights are 1, so distance == hop count
    const order = bfs(7, edges, false, 0);
    for (let i = 1; i < order.length; i += 1) assert.ok(hops[order[i - 1]] <= hops[order[i]]);
  });
});
