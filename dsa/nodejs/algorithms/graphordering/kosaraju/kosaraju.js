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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link kosaraju}: the strongly connected components of a small directed
 * graph, a DAG (all singletons), a self-loop and the error for a bad endpoint.
 *
 * Run from `dsa/nodejs`: `node algorithms/graphordering/kosaraju/kosaraju.js`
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

  console.log("== Kosaraju's strongly connected components ==");
  // Two cycles 0 -> 1 -> 2 -> 0 and 3 -> 4 -> 3, linked one way by 2 -> 3, plus 5 alone.
  const edges = [[0, 1], [1, 2], [2, 0], [2, 3], [3, 4], [4, 3], [4, 5]];
  // Pass 1 records finish order; pass 2 runs DFS on the reversed graph in reverse finish order.
  run(`kosaraju(6, ${show(edges)})`, () => kosaraju(6, edges));
  run('DAG 0 -> 1 -> 2 (every vertex alone)', () => kosaraju(3, [[0, 1], [1, 2]]));
  run('self-loop 0 -> 0 does not merge anything', () => kosaraju(2, [[0, 0]]));
  run('edge case: no vertices', () => kosaraju(0, []));
  run('error: edge [0, 2] with 2 vertices', () => kosaraju(2, [[0, 2]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
