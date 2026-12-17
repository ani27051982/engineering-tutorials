// Integration: both topological sorts (Kahn, DFS) return valid orders on random DAGs, both
// return [] exactly when cycle detection finds a directed cycle, and a graph is cyclic exactly
// when it has a self-loop or an SCC (Tarjan) with more than one vertex.
//
// Author: Animesh Kumar Dubey
import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import { topologicalSortKahn } from '../../algorithms/graphordering/topologicalsortkahn/topological-sort-kahn.js';
import { topologicalSortDfs } from '../../algorithms/graphordering/topologicalsortdfs/topological-sort-dfs.js';
import { tarjan } from '../../algorithms/graphordering/tarjan/tarjan.js';
import { hasCycle } from '../../algorithms/graphtraversal/cycledetection/has-cycle.js';
import { mulberry32, randomInt } from '../helpers/random.js';
import { coreRandomEdges } from '../helpers/core-random-graph.js';

/**
 * Whether `order` is a permutation of 0..n-1 with every edge going forward.
 * @param {number} n
 * @param {number[][]} edges
 * @param {number[]} order
 * @returns {boolean}
 */
function isTopologicalOrder(n, edges, order) {
  if (order.length !== n || new Set(order).size !== n) return false;
  const position = new Array(n);
  order.forEach((v, i) => {
    position[v] = i;
  });
  return edges.every(([u, v]) => position[u] < position[v]);
}

describe('topological sorts are valid and agree with cycle detection', () => {
  const random = mulberry32(2026);

  it('random DAGs (every edge goes from a lower to a higher rank of a random ranking)', () => {
    for (let round = 0; round < 60; round += 1) {
      const n = randomInt(random, 1, 15);
      const rank = Array.from({ length: n }, () => random());
      const edges = coreRandomEdges(random, n, randomInt(random, 0, 30), 1, 1)
        .filter(([u, v]) => u !== v)
        .map(([u, v]) => (rank[u] < rank[v] ? [u, v] : [v, u]));
      assert.equal(hasCycle(n, edges, true), false);
      assert.ok(isTopologicalOrder(n, edges, topologicalSortKahn(n, edges)), 'kahn');
      assert.ok(isTopologicalOrder(n, edges, topologicalSortDfs(n, edges)), 'dfs');
    }
  });

  it('random directed multigraphs: [] exactly when there is a cycle', () => {
    for (let round = 0; round < 100; round += 1) {
      const n = randomInt(random, 1, 10);
      const edges = coreRandomEdges(random, n, randomInt(random, 0, 14), 1, 1);
      const cyclic = hasCycle(n, edges, true);
      const kahn = topologicalSortKahn(n, edges);
      const dfs = topologicalSortDfs(n, edges);
      assert.equal(kahn.length === 0, cyclic);
      assert.equal(dfs.length === 0, cyclic);
      if (!cyclic) {
        assert.ok(isTopologicalOrder(n, edges, kahn));
        assert.ok(isTopologicalOrder(n, edges, dfs));
      }
      const selfLoop = edges.some(([u, v]) => u === v);
      assert.equal(cyclic, selfLoop || tarjan(n, edges).length < n);
    }
  });
});
