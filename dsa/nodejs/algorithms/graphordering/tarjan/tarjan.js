/**
 * Tarjan's strongly connected components (one DFS with low-links).
 *
 * @module algorithms/graphordering/tarjan/tarjan
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList } from '../../graphutil/adjacency.js';
import { normaliseGroups } from '../../graphutil/groups.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/** Discovery index of a vertex the DFS has not reached yet. */
const UNVISITED = -1;

/**
 * Strongly connected components in ONE depth-first search.
 *
 * - `index[u]`: when u was discovered (0, 1, 2, …).
 * - `low[u]`: the smallest index reachable from u's DFS subtree using tree
 *   edges plus at most one edge to a vertex STILL ON THE STACK.
 * - Every discovered vertex is pushed on an explicit stack and stays there
 *   until its SCC is complete.
 * After exploring u's neighbours, `low[u] === index[u]` means nothing below u
 * reaches higher up: u is the ROOT of an SCC, made of u and everything above
 * it on the stack. Pop them off as one component.
 *
 * The "still on the stack" test is essential: a vertex that is visited but
 * already popped belongs to a FINISHED SCC, and an edge into it (a cross edge)
 * must not lower `low[u]`, or two different SCCs would be merged.
 * A self-loop sets `low[u] = min(low[u], index[u])`, which changes nothing:
 * the vertex stays a singleton SCC. Recursion depth is at most V.
 *
 * Time O(V + E), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges directed `[u, v]` (weights ignored)
 * @returns {number[][]} normalised SCCs: each sorted, ordered by smallest vertex; `[]` for n = 0
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function tarjan(n, edges) {
  const adjacency = buildAdjacencyList(n, edges, true);
  const index = new Array(n).fill(UNVISITED);
  const low = new Array(n).fill(0);
  const onStack = new Array(n).fill(false);
  /** @type {number[]} */
  const stack = [];
  /** @type {number[][]} */
  const components = [];
  let counter = 0;

  /** @param {number} u */
  const visit = (u) => {
    index[u] = counter;
    low[u] = counter;
    counter += 1;
    stack.push(u);
    onStack[u] = true;
    for (const { to } of adjacency[u]) {
      if (index[to] === UNVISITED) {
        visit(to);
        low[u] = Math.min(low[u], low[to]);
      } else if (onStack[to]) {
        low[u] = Math.min(low[u], index[to]);
      }
    }
    if (low[u] === index[u]) {
      const component = [];
      let x;
      do {
        x = /** @type {number} */ (stack.pop());
        onStack[x] = false;
        component.push(x);
      } while (x !== u);
      components.push(component);
    }
  };
  for (let s = 0; s < n; s += 1) if (index[s] === UNVISITED) visit(s);
  return normaliseGroups(components);
}
