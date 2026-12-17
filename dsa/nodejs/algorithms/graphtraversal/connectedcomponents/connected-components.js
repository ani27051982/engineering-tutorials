/**
 * Connected components of an undirected graph.
 *
 * @module algorithms/graphtraversal/connectedcomponents/connected-components
 *
 * @author Animesh Kumar Dubey
 */
import { Queue } from '../../../datastructures/queue/queue.js';
import { buildAdjacencyList } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Connected components: the maximal groups of vertices joined by paths.
 * Edges are always treated as UNDIRECTED (for directed graphs see the strongly
 * connected components in `graphordering/kosaraju` and `graphordering/tarjan`).
 *
 * Start a BFS from every vertex not yet assigned, in ascending order; each BFS
 * collects exactly one component. Isolated vertices are singleton components.
 *
 * Output is NORMALISED: each component sorted ascending, components ordered by
 * their smallest vertex. Because start vertices are tried in ascending order,
 * each BFS starts at the smallest vertex of its component, so the components
 * already come out in the right order; only their members need sorting.
 *
 * Time O(V + E) for the traversals plus O(V log V) to sort the members.
 * Space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v]` or `[u, v, w]` (weights ignored)
 * @returns {number[][]} normalised components; `[]` when `n` is 0
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function connectedComponents(n, edges) {
  const adjacency = buildAdjacencyList(n, edges, false);
  const seen = new Array(n).fill(false);
  const components = [];
  for (let start = 0; start < n; start += 1) {
    if (seen[start]) continue;
    const component = [];
    /** @type {Queue<number>} */
    const queue = new Queue();
    seen[start] = true;
    queue.enqueue(start);
    while (!queue.isEmpty()) {
      const u = queue.dequeue();
      component.push(u);
      for (const { to } of adjacency[u]) {
        if (!seen[to]) {
          seen[to] = true;
          queue.enqueue(to);
        }
      }
    }
    components.push(component.sort((a, b) => a - b));
  }
  return components;
}
