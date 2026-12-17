/**
 * Prim's minimum spanning forest (lazy version with a binary heap).
 *
 * @module algorithms/minimumspanningtree/prim/prim
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList } from '../../graphutil/adjacency.js';
import { MinHeap } from '../../graphutil/min-heap.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Prim: grow ONE tree from a root, always adding the cheapest edge that
 * leaves the tree.
 *
 * "Lazy" version: every edge from a new tree vertex goes into a min-heap keyed
 * by weight. Popping an edge whose far end is already in the tree is a STALE
 * entry (that vertex joined earlier via a cheaper edge): skip it. Without this
 * check a vertex can be added twice and the "tree" gets a cycle.
 * When the heap runs dry the current tree is complete; restart from the
 * smallest vertex not in the forest yet, so a disconnected graph gives a
 * minimum spanning FOREST, like Kruskal.
 * Self-loops are never chosen (their far end is already in the tree).
 *
 * Edges are UNDIRECTED, weights default to 1 and may be negative. When several
 * MSTs exist (equal weights), the one returned depends on heap tie-breaks;
 * the total weight and edge count do not.
 *
 * Time O(E log E) (each edge enters the heap at most twice), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges undirected `[u, v, w]` (or `[u, v]` for weight 1)
 * @returns {number[][]} chosen edges `[u, v, w]` in the order they were added, `u` already in the tree
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function prim(n, edges) {
  const adjacency = buildAdjacencyList(n, edges, false);
  const inTree = new Array(n).fill(false);
  const forest = [];
  for (let root = 0; root < n; root += 1) {
    if (inTree[root]) continue;
    /** @type {MinHeap<[number, number]>} values are [from, to] */
    const heap = new MinHeap();
    /** @param {number} u vertex that just joined the tree */
    const addVertex = (u) => {
      inTree[u] = true;
      for (const { to, weight } of adjacency[u]) if (!inTree[to]) heap.push(weight, [u, to]);
    };
    addVertex(root);
    while (heap.size() > 0) {
      const [weight, [from, to]] = /** @type {[number, [number, number]]} */ (heap.pop());
      if (inTree[to]) continue; // stale: `to` joined through a cheaper edge already
      forest.push([from, to, weight]);
      addVertex(to);
    }
  }
  return forest;
}
