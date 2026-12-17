/**
 * Dijkstra's single-source shortest paths on plain graph inputs.
 *
 * @module algorithms/shortestpath/dijkstra/dijkstra
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList, checkVertex, UNREACHABLE } from '../../graphutil/adjacency.js';
import { MinHeap } from '../../graphutil/min-heap.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Dijkstra's single-source shortest paths with a binary heap ("lazy deletion":
 * a vertex may sit in the heap several times; stale entries are skipped on pop).
 * Correct only for non-negative weights: once a vertex is popped its distance
 * is final, which a negative edge could later undercut.
 * Time O((V + E) log V), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v, w]` (or `[u, v]` for weight 1)
 * @param {boolean} directed when false every edge goes both ways
 * @param {number} source start vertex
 * @returns {number[]} distance per vertex, {@link UNREACHABLE} (-1) when unreachable
 * @throws {RangeError} on an invalid vertex or a negative edge weight
 */
export function dijkstra(n, edges, directed, source) {
  const adjacency = buildAdjacencyList(n, edges, directed);
  checkVertex(n, source);
  if (edges.some(([, , w = 1]) => w < 0)) throw new RangeError('dijkstra requires non-negative edge weights');
  const dist = new Array(n).fill(Infinity);
  const done = new Array(n).fill(false);
  /** @type {MinHeap<number>} */
  const heap = new MinHeap();
  dist[source] = 0;
  heap.push(0, source);
  while (heap.size() > 0) {
    const [d, u] = /** @type {[number, number]} */ (heap.pop());
    if (done[u]) continue; // stale entry: u was already settled with a smaller distance
    done[u] = true;
    for (const { to, weight } of adjacency[u]) {
      const candidate = d + weight;
      if (candidate < dist[to]) {
        dist[to] = candidate;
        heap.push(candidate, to);
      }
    }
  }
  return dist.map((d) => (d === Infinity ? UNREACHABLE : d));
}
