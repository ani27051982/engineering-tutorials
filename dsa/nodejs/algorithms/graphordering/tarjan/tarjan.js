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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link tarjan}: the same graph as the Kosaraju demo (same components, one DFS
 * instead of two), a cross edge that must not merge components and the error for a bad endpoint.
 *
 * Run from `dsa/nodejs`: `node algorithms/graphordering/tarjan/tarjan.js`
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

  console.log("== Tarjan's strongly connected components ==");
  const edges = [[0, 1], [1, 2], [2, 0], [2, 3], [3, 4], [4, 3], [4, 5]];
  // low[u] === index[u] marks the root of a component: pop it off the stack in one go.
  run(`tarjan(6, ${show(edges)})`, () => tarjan(6, edges));
  // 1 -> 0 reaches a finished (popped) component: the "on stack" test stops it lowering low[1].
  run('edge 1 -> 0 into the finished component [0]', () => tarjan(2, [[1, 0]]));
  run('cycle 0 -> 1 -> 2 -> 0 (one component)', () => tarjan(3, [[0, 1], [1, 2], [2, 0]]));
  run('edge case: no vertices', () => tarjan(0, []));
  run('error: vertex count 1.5', () => tarjan(1.5, []));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
