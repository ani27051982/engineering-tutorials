/**
 * Prim's minimum spanning forest (lazy version with a binary heap).
 *
 * @module algorithms/minimumspanningtree/prim/prim
 *
 * @author Animesh Kumar Dubey
 */
import { buildAdjacencyList } from '../../graphutil/adjacency.js';
import { MinHeap } from '../../graphutil/min-heap.js';

/** @typedef {import('../../graphutil/adjacency.js').InputEdge} InputEdge */

/**
 * Prim: grow ONE tree from a root, always adding the cheapest edge that
 * leaves the tree.
 *
 * "Lazy" version: every edge from a new tree vertex goes into a min-heap keyed
 * by weight. Popping an edge whose far end is already in the tree is a STALE
 * entry (that vertex joined earlier via a cheaper edge): skip it. Without this
 * check a vertex can be added twice and the "tree" gets a cycle.
 * When the heap runs dry the current tree is complete; restart from the
 * smallest vertex not in the forest yet, so a disconnected graph gives a
 * minimum spanning FOREST, like Kruskal.
 * Self-loops are never chosen (their far end is already in the tree).
 *
 * Edges are UNDIRECTED, weights default to 1 and may be negative. When several
 * MSTs exist (equal weights), the one returned depends on heap tie-breaks;
 * the total weight and edge count do not.
 *
 * Time O(E log E) (each edge enters the heap at most twice), space O(V + E).
 * @param {number} n vertex count (ids `0 .. n-1`)
 * @param {ReadonlyArray<InputEdge>} edges undirected `[u, v, w]` (or `[u, v]` for weight 1)
 * @returns {number[][]} chosen edges `[u, v, w]` in the order they were added, `u` already in the tree
 * @throws {RangeError} if `n` or an edge endpoint is invalid
 */
export function prim(n, edges) {
  const adjacency = buildAdjacencyList(n, edges, false);
  const inTree = new Array(n).fill(false);
  const forest = [];
  for (let root = 0; root < n; root += 1) {
    if (inTree[root]) continue;
    /** @type {MinHeap<[number, number]>} values are [from, to] */
    const heap = new MinHeap();
    /** @param {number} u vertex that just joined the tree */
    const addVertex = (u) => {
      inTree[u] = true;
      for (const { to, weight } of adjacency[u]) if (!inTree[to]) heap.push(weight, [u, to]);
    };
    addVertex(root);
    while (heap.size() > 0) {
      const [weight, [from, to]] = /** @type {[number, [number, number]]} */ (heap.pop());
      if (inTree[to]) continue; // stale: `to` joined through a cheaper edge already
      forest.push([from, to, weight]);
      addVertex(to);
    }
  }
  return forest;
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link prim}: the tree grown from vertex 0 on the same graph as the Kruskal
 * demo (same total weight), a disconnected graph and the error for a bad endpoint.
 *
 * Run from `dsa/nodejs`: `node algorithms/minimumspanningtree/prim/prim.js`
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

  console.log("== Prim's minimum spanning tree ==");
  const edges = [[0, 1, 4], [0, 2, 3], [1, 2, 1], [1, 3, 2], [2, 3, 4], [3, 4, 2], [4, 5, 6]];
  console.log(`graph: 6 vertices, edges ${show(edges)}`);
  // Grows one tree: always the cheapest heap edge leaving it; stale edges (both ends inside) are skipped.
  const tree = prim(6, edges);
  console.log(`chosen edges [inTree, newVertex, w] -> ${show(tree)}`);
  console.log(`total weight -> ${tree.reduce((sum, [, , w]) => sum + w, 0)} (same as Kruskal)`);
  run('disconnected: 0-1 and 2-3', () => prim(4, [[0, 1, 5], [2, 3, 7]]));
  run('edge case: no vertices', () => prim(0, []));
  run('error: edge [0, 4] with 3 vertices', () => prim(3, [[0, 4, 1]]));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
