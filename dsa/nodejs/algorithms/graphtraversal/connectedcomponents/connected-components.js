/**
 * Connected components of an undirected graph.
 *
 * @module algorithms/graphtraversal/connectedcomponents/connected-components
 *
 * @author Animesh Kumar Dubey
 */
import { Queue } from '../../../datastructures/queue/queue.js';
import { buildAdjacencyList } from '../../graphutil/adjacency.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Connected components: the maximal groups of vertices joined by paths.
 * Edges are always treated as UNDIRECTED (for directed graphs see the strongly
 * connected components in `graphordering/kosaraju` and `graphordering/tarjan`).
 *
 * Start a BFS from every vertex not yet assigned, in ascending order; each BFS
 * collects exactly one component. Isolated vertices are singleton components.
 *
 * Output is NORMALISED: each component sorted ascending, components ordered by
 * their smallest vertex. Because start vertices are tried in ascending order,
 * each BFS starts at the smallest vertex of its component, so the components
 * already come out in the right order; only their members need sorting.
 *
 * Time O(V + E) for the traversals plus O(V log V) to sort the members.
 * Space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges `[u, v]` or `[u, v, w]` (weights ignored)
 * @returns {number[][]} normalised components; `[]` when `n` is 0
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function connectedComponents(n, edges) {
  const adjacency = buildAdjacencyList(n, edges, false);
  const seen = new Array(n).fill(false);
  const components = [];
  for (let start = 0; start < n; start += 1) {
    if (seen[start]) continue;
    const component = [];
    /** @type {Queue<number>} */
    const queue = new Queue();
    seen[start] = true;
    queue.enqueue(start);
    while (!queue.isEmpty()) {
      const u = queue.dequeue();
      component.push(u);
      for (const { to } of adjacency[u]) {
        if (!seen[to]) {
          seen[to] = true;
          queue.enqueue(to);
        }
      }
    }
    components.push(component.sort((a, b) => a - b));
  }
  return components;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link connectedComponents}: three components including an isolated vertex,
 * a connected graph, the empty graph and the error for a bad endpoint.
 *
 * Run from `dsa/nodejs`: `node algorithms/graphtraversal/connectedcomponents/connected-components.js`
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

  console.log('== Connected components ==');
  const edges = [[0, 1], [1, 2], [3, 4], [6, 5]];
  // Output is normalised: members sorted, components ordered by their smallest vertex.
  run(`connectedComponents(7, ${show(edges)})`, () => connectedComponents(7, edges));
  run('connected graph 0-1-2-3', () => connectedComponents(4, [[0, 1], [1, 2], [2, 3]]));
  // Direction is ignored: 1 -> 0 still joins 0 and 1.
  run('edge 1->0 joins both ways', () => connectedComponents(2, [[1, 0]]));
  run('edge case: no vertices', () => connectedComponents(0, []));
  run('error: edge [0, 3] with 3 vertices', () => connectedComponents(3, [[0, 3]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
