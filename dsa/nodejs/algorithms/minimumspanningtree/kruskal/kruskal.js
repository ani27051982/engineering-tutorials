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
