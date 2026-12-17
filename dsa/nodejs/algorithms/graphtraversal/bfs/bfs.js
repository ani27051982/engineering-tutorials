/**
 * Breadth-first search on plain graph inputs.
 *
 * @module algorithms/graphtraversal/bfs/bfs
 *
 * @author Animesh Kumar Dubey
 */
import { Queue } from '../../../datastructures/queue/queue.js';
import { buildAdjacencyList, checkVertex } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Breadth-first search: visits vertices in order of hop distance from `source`.
 * Uses the tutorial circular-buffer {@link Queue} (FIFO is what makes it "breadth" first).
 * A vertex is marked seen when it is ENQUEUED, not when dequeued, so it is queued once.
 * Neighbours are taken in adjacency (edge insertion) order.
 * Time O(V + E), space O(V + E) including the adjacency lists.
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v]` or `[u, v, w]` (weights are ignored)
 * @param {boolean} directed when false every edge goes both ways
 * @param {number} source start vertex
 * @returns {number[]} visit order of every vertex reachable from `source`
 * @throws {RangeError} if `n`, an edge endpoint or `source` is invalid
 */
export function bfs(n, edges, directed, source) {
  const adjacency = buildAdjacencyList(n, edges, directed);
  checkVertex(n, source);
  const seen = new Array(n).fill(false);
  const order = [];
  /** @type {Queue<number>} */
  const queue = new Queue();
  seen[source] = true;
  queue.enqueue(source);
  while (!queue.isEmpty()) {
    const u = queue.dequeue();
    order.push(u);
    for (const { to } of adjacency[u]) {
      if (!seen[to]) {
        seen[to] = true;
        queue.enqueue(to);
      }
    }
  }
  return order;
}
