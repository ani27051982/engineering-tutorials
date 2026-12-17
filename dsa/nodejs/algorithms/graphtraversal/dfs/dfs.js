/**
 * Depth-first search on plain graph inputs.
 *
 * @module algorithms/graphtraversal/dfs/dfs
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList, checkVertex } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Depth-first search, recursive pre-order: record a vertex, then explore each
 * neighbour fully (in adjacency order) before the next one.
 * Time O(V + E), space O(V + E): adjacency lists plus recursion that can reach
 * V frames on a long path (Node's stack holds roughly 10,000).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v]` or `[u, v, w]` (weights are ignored)
 * @param {boolean} directed when false every edge goes both ways
 * @param {number} source start vertex
 * @returns {number[]} visit order of every vertex reachable from `source`
 * @throws {RangeError} if `n`, an edge endpoint or `source` is invalid
 */
export function dfs(n, edges, directed, source) {
  const adjacency = buildAdjacencyList(n, edges, directed);
  checkVertex(n, source);
  const seen = new Array(n).fill(false);
  /** @type {number[]} */
  const order = [];
  /** @param {number} u */
  const visit = (u) => {
    seen[u] = true;
    order.push(u);
    for (const { to } of adjacency[u]) {
      if (!seen[to]) visit(to);
    }
  };
  visit(source);
  return order;
}
