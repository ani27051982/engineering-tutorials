/**
 * Depth-first search on plain graph inputs.
 *
 * @module algorithms/graphtraversal/dfs/dfs
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList, checkVertex } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Depth-first search, recursive pre-order: record a vertex, then explore each
 * neighbour fully (in adjacency order) before the next one.
 * Time O(V + E), space O(V + E): adjacency lists plus recursion that can reach
 * V frames on a long path (Node's stack holds roughly 10,000).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v]` or `[u, v, w]` (weights are ignored)
 * @param {boolean} directed when false every edge goes both ways
 * @param {number} source start vertex
 * @returns {number[]} visit order of every vertex reachable from `source`
 * @throws {RangeError} if `n`, an edge endpoint or `source` is invalid
 */
export function dfs(n, edges, directed, source) {
  const adjacency = buildAdjacencyList(n, edges, directed);
  checkVertex(n, source);
  const seen = new Array(n).fill(false);
  /** @type {number[]} */
  const order = [];
  /** @param {number} u */
  const visit = (u) => {
    seen[u] = true;
    order.push(u);
    for (const { to } of adjacency[u]) {
      if (!seen[to]) visit(to);
    }
  };
  visit(source);
  return order;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link dfs}: pre-order visit order on a small graph (compare it with BFS),
 * directed edges, an isolated vertex and the error for a bad edge.
 *
 * Run from `dsa/nodejs`: `node algorithms/graphtraversal/dfs/dfs.js`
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

  console.log('== Depth-first search ==');
  //   0 - 1 - 3
  //   |   |
  //   2 - 4      5 (isolated)
  const edges = [[0, 1], [0, 2], [1, 3], [1, 4], [2, 4]];
  console.log(`graph: 6 vertices, edges ${show(edges)}`);
  // Goes deep first: 0 -> 1 -> 3, back up, 1 -> 4 -> 2. (BFS would give 0, 1, 2, 3, 4.)
  run('dfs(undirected, source 0)', () => dfs(6, edges, false, 0));
  run('dfs(directed, source 0)', () => dfs(6, edges, true, 0));
  run('dfs(undirected, source 5) (isolated vertex)', () => dfs(6, edges, false, 5));
  run('edge case: one vertex, no edges', () => dfs(1, [], false, 0));
  run('error: edge [0, 7] in a 6-vertex graph', () => dfs(6, [[0, 7]], false, 0));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
