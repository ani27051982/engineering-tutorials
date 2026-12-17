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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link topologicalSortDfs}: the same DAG as the Kahn demo (a different but
 * valid order), vertices with no edges, a cycle and the error for a bad endpoint.
 *
 * Run from `dsa/nodejs`: `node algorithms/graphordering/topologicalsortdfs/topological-sort-dfs.js`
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

  console.log('== Topological sort (reverse DFS finish order) ==');
  const prereqs = [[0, 1], [0, 2], [1, 3], [2, 3]];
  // 3 finishes first, then 1, 2, 0; reversed that is a valid order.
  run(`topologicalSortDfs(4, ${show(prereqs)})`, () => topologicalSortDfs(4, prereqs));
  run('no edges, 3 vertices (descending)', () => topologicalSortDfs(3, []));
  // Meeting a GREY vertex (still on the DFS path) is a back edge: a cycle.
  run('cycle 0 -> 1 -> 2 -> 0 (no order)', () => topologicalSortDfs(3, [[0, 1], [1, 2], [2, 0]]));
  run('edge case: no vertices', () => topologicalSortDfs(0, []));
  run('error: edge [-1, 0]', () => topologicalSortDfs(2, [[-1, 0]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
