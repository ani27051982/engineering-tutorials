/**
 * Kruskal's minimum spanning forest.
 *
 * @module algorithms/minimumspanningtree/kruskal/kruskal
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList } from '../../graphutil/adjacency.js';
import { UnionFind } from '../../graphutil/union-find.js';
import { mergeSort } from '../../sorting/mergesort/merge-sort.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Kruskal: take edges from cheapest to most expensive and keep each one that
 * joins two different trees.
 *
 * 1. STABLE sort of the edges by weight (merge sort, so equal weights keep
 *    their input order and the result is fully deterministic).
 * 2. Union-find starts with every vertex alone. An edge is accepted iff
 *    `union(u, v)` merges two different sets; an edge inside one set would
 *    close a cycle (self-loops are therefore never accepted).
 * Correctness (cut property): the cheapest edge leaving any group of vertices
 * belongs to some minimum spanning tree, and each accepted edge is exactly
 * that for the tree it extends.
 *
 * Edges are UNDIRECTED, weights default to 1 and may be negative, parallel
 * edges are allowed. A disconnected graph gives a minimum spanning FOREST of
 * `n - components` edges (not an error).
 *
 * Time O(E log E) (the sort dominates; union-find is nearly O(1) amortized).
 * Space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges undirected `[u, v, w]` (or `[u, v]` for weight 1)
 * @returns {number[][]} accepted edges in acceptance order, each `[u, v, w]` exactly as given
 *   (orientation unchanged, missing weight filled in as 1)
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function kruskal(n, edges) {
  buildAdjacencyList(n, edges, false); // validates n and every endpoint before any work
  const weighted = edges.map(([u, v, w = 1]) => [u, v, w]);
  const byWeight = mergeSort(weighted, (a, b) => a[2] - b[2]);
  const sets = new UnionFind(n);
  const tree = [];
  for (const edge of byWeight) {
    if (sets.union(edge[0], edge[1])) tree.push(edge);
  }
  return tree;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link kruskal}: the accepted edges and total weight on a small graph, a
 * rejected cycle edge, a disconnected graph (a forest) and the error for a bad endpoint.
 *
 * Run from `dsa/nodejs`: `node algorithms/minimumspanningtree/kruskal/kruskal.js`
 *
 * @returns {void}
 */
function main() {
  /** @param {unknown} v @returns {string} one-line, readable form of a demo value */
  const show = (v) =>
    Array.isArray(v)
      ? `[${v.map(show).join(', ')}]`
      : v !== null && typeof v === 'object'
        ? `{ ${Object.entries(v).map(([k, x]) => `${k}: ${show(x)}`).join(', ')} }`
        : typeof v === 'number' ? String(v) : (JSON.stringify(v) ?? String(v));
  /**
   * Prints `label -> result`, or `label -> error: <name>: <message>` when the call throws,
   * so the demo can show error paths without stopping.
   * @param {string} label
   * @param {() => unknown} fn
   */
  const run = (label, fn) => {
    try {
      console.log(`${label} -> ${show(fn())}`);
    } catch (err) {
      console.log(`${label} -> error: ${err instanceof Error ? `${err.name}: ${err.message}` : String(err)}`);
    }
  };

  console.log("== Kruskal's minimum spanning tree ==");
  const edges = [[0, 1, 4], [0, 2, 3], [1, 2, 1], [1, 3, 2], [2, 3, 4], [3, 4, 2], [4, 5, 6]];
  console.log(`graph: 6 vertices, edges ${show(edges)}`);
  // Cheapest first; an edge whose ends are already connected (union fails) would close a cycle.
  const tree = kruskal(6, edges);
  console.log(`accepted edges -> ${show(tree)}`);
  console.log(`total weight -> ${tree.reduce((sum, [, , w]) => sum + w, 0)} (n - 1 = 5 edges)`);
  run('disconnected: 0-1 and 2-3 (a spanning forest)', () => kruskal(4, [[0, 1, 5], [2, 3, 7]]));
  run('edge case: no edges', () => kruskal(3, []));
  run('error: edge [0, 4] with 3 vertices', () => kruskal(3, [[0, 4, 1]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
