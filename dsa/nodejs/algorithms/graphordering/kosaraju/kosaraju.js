/**
 * Kosaraju's strongly connected components (two DFS passes).
 *
 * @module algorithms/graphordering/kosaraju/kosaraju
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList } from '../../graphutil/adjacency.js';
import { normaliseGroups } from '../../graphutil/groups.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Strongly connected components (SCCs): maximal groups of vertices where every
 * vertex can reach every other along directed edges.
 *
 * Pass 1: DFS over vertices 0..n-1 recording FINISH order.
 * Pass 2: DFS on the TRANSPOSED graph (every edge reversed), taking start
 * vertices in DECREASING finish time; each DFS tree is one SCC.
 *
 * Why it works: the vertex that finishes last lies in a "source" SCC of the
 * condensation (no edges enter it from other SCCs). In the transposed graph
 * that SCC becomes a sink: a DFS from it cannot leave it, so it collects
 * exactly that SCC. Removing it and repeating with the next-latest finisher
 * peels off the SCCs one at a time.
 * A self-loop does not merge anything: that vertex is a singleton SCC.
 * Recursion depth is at most V.
 *
 * Time O(V + E), space O(V + E) (the graph and its transpose).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges directed `[u, v]` (weights ignored)
 * @returns {number[][]} normalised SCCs: each sorted, ordered by smallest vertex; `[]` for n = 0
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function kosaraju(n, edges) {
  const adjacency = buildAdjacencyList(n, edges, true);
  /** @type {number[][]} */
  const transposed = Array.from({ length: n }, () => []);
  for (const [u, v] of edges) transposed[v].push(u);

  const seen = new Array(n).fill(false);
  /** @type {number[]} */
  const finishOrder = [];
  /** @param {number} u */
  const firstPass = (u) => {
    seen[u] = true;
    for (const { to } of adjacency[u]) if (!seen[to]) firstPass(to);
    finishOrder.push(u);
  };
  for (let s = 0; s < n; s += 1) if (!seen[s]) firstPass(s);

  const assigned = new Array(n).fill(false);
  /** @type {number[][]} */
  const components = [];
  /**
   * @param {number} u
   * @param {number[]} component collects the vertices of the current SCC
   */
  const secondPass = (u, component) => {
    assigned[u] = true;
    component.push(u);
    for (const from of transposed[u]) if (!assigned[from]) secondPass(from, component);
  };
  for (let i = finishOrder.length - 1; i >= 0; i -= 1) {
    const u = finishOrder[i];
    if (assigned[u]) continue;
    /** @type {number[]} */
    const component = [];
    secondPass(u, component);
    components.push(component);
  }
  return normaliseGroups(components);
}
