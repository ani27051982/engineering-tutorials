/**
 * Topological sort by Kahn's algorithm on plain graph inputs.
 *
 * @module algorithms/graphordering/topologicalsortkahn/topological-sort-kahn
 *
 * @author Animesh Kumar Dubey
 */
import { Queue } from '../../../datastructures/queue/queue.js';
import { buildAdjacencyList, inDegrees } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Topological order by Kahn's algorithm: repeatedly take a vertex with no
 * remaining incoming edges. The FIFO queue is seeded with zero in-degree
 * vertices in ascending id, which makes the result deterministic.
 * The edges are always read as DIRECTED (`[u, v]` means u must come before v);
 * a topological order of an undirected graph does not exist.
 * Time O(V + E), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges directed `[u, v]` (a weight, if any, is ignored)
 * @returns {number[]} a topological order, or `[]` if the graph has a cycle
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function topologicalSortKahn(n, edges) {
  const adjacency = buildAdjacencyList(n, edges, true);
  const inDegree = inDegrees(n, edges);
  /** @type {Queue<number>} */
  const queue = new Queue();
  for (let v = 0; v < n; v += 1) if (inDegree[v] === 0) queue.enqueue(v);

  const order = [];
  while (!queue.isEmpty()) {
    const u = queue.dequeue();
    order.push(u);
    for (const { to } of adjacency[u]) {
      inDegree[to] -= 1;
      if (inDegree[to] === 0) queue.enqueue(to);
    }
  }
  // Vertices on a cycle never reach in-degree 0, so they are missing from `order`.
  return order.length === n ? order : [];
}
