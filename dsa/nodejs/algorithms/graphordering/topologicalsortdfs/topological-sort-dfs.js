/**
 * Topological sort by depth-first search (reverse post-order).
 *
 * @module algorithms/graphordering/topologicalsortdfs/topological-sort-dfs
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

const WHITE = 0; // not visited
const GREY = 1; // on the current DFS path
const BLACK = 2; // finished

/**
 * Topological order as the REVERSE of DFS finishing order.
 *
 * A vertex FINISHES only after everything reachable from it has finished, so
 * for every edge `u→v` in a DAG, v finishes before u. Reversing the finish
 * order therefore puts u before v for every edge. (Pre-order would not work:
 * `0→2, 1→2` could visit 2 before 1.)
 *
 * DFS starts from vertices 0, 1, …, n-1 in ascending order (skipping visited
 * ones) and follows neighbours in adjacency order, which makes the answer
 * deterministic: with no edges and n = 3 it is `[2, 1, 0]`.
 * Meeting a GREY vertex (still on the DFS path, self-loop included) means a
 * back edge, i.e. a cycle: no topological order exists, return `[]`.
 * Edges are always DIRECTED; weights are ignored. Recursion depth is at most V.
 *
 * Time O(V + E), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges directed `[u, v]` (a weight, if any, is ignored)
 * @returns {number[]} a topological order, or `[]` if the graph has a cycle (also `[]` for n = 0)
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function topologicalSortDfs(n, edges) {
  const adjacency = buildAdjacencyList(n, edges, true);
  const colour = new Array(n).fill(WHITE);
  /** @type {number[]} */
  const finished = [];
  /**
   * @param {number} u
   * @returns {boolean} false if a cycle was found below u
   */
  const visit = (u) => {
    colour[u] = GREY;
    for (const { to } of adjacency[u]) {
      if (colour[to] === GREY) return false; // back edge: cycle
      if (colour[to] === WHITE && !visit(to)) return false;
    }
    colour[u] = BLACK;
    finished.push(u);
    return true;
  };
  for (let s = 0; s < n; s += 1) {
    if (colour[s] === WHITE && !visit(s)) return [];
  }
  return finished.reverse();
}
