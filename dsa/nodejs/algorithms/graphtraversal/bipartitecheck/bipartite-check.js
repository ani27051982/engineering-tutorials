/**
 * Bipartite check (two-colouring) of an undirected graph.
 *
 * @module algorithms/graphtraversal/bipartitecheck/bipartite-check
 *
 * @author Animesh Kumar Dubey
 */
import { Queue } from '../../../datastructures/queue/queue.js';
import { buildAdjacencyList } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/** Colour of a vertex not reached yet. */
const UNCOLOURED = -1;

/**
 * Canonical 2-colouring of an undirected graph, or `[]` if none exists.
 *
 * BFS from every uncoloured vertex in ascending order; the start gets colour 0
 * and every neighbour the opposite colour of the vertex that reached it. An
 * edge between two vertices of the SAME colour proves an odd cycle (or a
 * self-loop), so the graph is not bipartite.
 *
 * Why the answer is unique: a connected bipartite graph has exactly two
 * 2-colourings (swap the colours). Giving each component's smallest vertex
 * colour 0 (it is always the BFS start, since starts are tried in ascending
 * order) pins one of them, whatever traversal order is used.
 *
 * Time O(V + E), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v]` or `[u, v, w]` (weights ignored)
 * @returns {number[]} colour 0 or 1 per vertex, or `[]` when not bipartite
 *   (also `[]` for `n = 0`, which IS bipartite: use {@link isBipartite} for the yes/no)
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function bipartiteColoring(n, edges) {
  const adjacency = buildAdjacencyList(n, edges, false);
  const colour = new Array(n).fill(UNCOLOURED);
  for (let start = 0; start < n; start += 1) {
    if (colour[start] !== UNCOLOURED) continue;
    colour[start] = 0;
    /** @type {Queue<number>} */
    const queue = new Queue();
    queue.enqueue(start);
    while (!queue.isEmpty()) {
      const u = queue.dequeue();
      for (const { to } of adjacency[u]) {
        if (colour[to] === UNCOLOURED) {
          colour[to] = 1 - colour[u];
          queue.enqueue(to);
        } else if (colour[to] === colour[u]) {
          return []; // same colour on both ends: odd cycle or self-loop
        }
      }
    }
  }
  return colour;
}

/**
 * Whether the undirected graph can be 2-coloured (has no odd cycle and no self-loop).
 * Time O(V + E), space O(V + E).
 * @param {number} n vertex count
 * @param {ReadonlyArray<InputEdge>} edges
 * @returns {boolean} true for the empty graph
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function isBipartite(n, edges) {
  return bipartiteColoring(n, edges).length === n;
}
