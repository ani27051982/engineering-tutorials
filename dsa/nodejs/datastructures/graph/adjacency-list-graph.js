/**
 * Graph stored as ADJACENCY LISTS: for every vertex `u`, the list of vertices
 * `u` has an edge to. Space is O(V + E), ideal for sparse graphs (most real
 * graphs: road maps, social networks, dependency graphs).
 *
 * The graph is simple and unweighted: vertices `0..n-1` fixed at construction,
 * no self-loops, no parallel edges. An UNDIRECTED edge `{u, v}` is stored in
 * both lists (`v` in `u`'s list and `u` in `v`'s) but counted once.
 *
 * Unlike the graph ALGORITHMS (`algorithms/graphutil`), which keep neighbours
 * in edge-insertion order, this class returns neighbours sorted ascending, so
 * the list and matrix representations answer every query identically.
 *
 * Shares its interface with {@link AdjacencyMatrixGraph}.
 *
 * @module datastructures/graph/adjacency-list-graph
 *
 * @author Animesh Kumar Dubey
 */
import { checkGraphVertex, checkNewEdge, checkVertexCount } from './graph-checks.js';

/**
 * Simple unweighted graph on adjacency lists. `deg` = degree of the vertex.
 *
 * | operation                    | time            |
 * |------------------------------|-----------------|
 * | addEdge / removeEdge / hasEdge | O(deg)        |
 * | neighbors                    | O(deg log deg)  |
 * | degree                       | O(1)            |
 * | inDegree (directed)          | O(V + E)        |
 * | edges                        | O(V + E log E)  |
 * | space                        | O(V + E)        |
 */
export class AdjacencyListGraph {
  /** @type {number[][]} */
  #adjacency;
  #directed;
  #edgeCount = 0;

  /**
   * @param {number} n number of vertices (`0..n-1`)
   * @param {boolean} [directed] default false
   * @throws {RangeError} if `n` is negative or not an integer
   */
  constructor(n, directed = false) {
    checkVertexCount(n);
    this.#adjacency = Array.from({ length: n }, () => []);
    this.#directed = Boolean(directed);
  }

  /**
   * Adds the edge `u -> v` (and `v -> u` when undirected). O(deg).
   * @param {number} u
   * @param {number} v
   * @returns {boolean} false if the edge already existed (for undirected graphs
   *   `addEdge(3, 0)` after `addEdge(0, 3)` is false)
   * @throws {RangeError} on an out-of-range vertex or a self-loop
   */
  addEdge(u, v) {
    checkNewEdge(u, v, this.#adjacency.length);
    if (this.#adjacency[u].includes(v)) return false; // no parallel edges
    this.#adjacency[u].push(v);
    if (!this.#directed) this.#adjacency[v].push(u);
    this.#edgeCount += 1;
    return true;
  }

  /**
   * Removes the edge (both directions when undirected). O(deg).
   * @param {number} u
   * @param {number} v
   * @returns {boolean} true if it existed
   * @throws {RangeError} on an out-of-range vertex
   */
  removeEdge(u, v) {
    this.#checkPair(u, v);
    if (!AdjacencyListGraph.#removeFrom(this.#adjacency[u], v)) return false;
    // Forgetting the reverse copy leaves a "half edge" v -> u behind.
    if (!this.#directed) AdjacencyListGraph.#removeFrom(this.#adjacency[v], u);
    this.#edgeCount -= 1;
    return true;
  }

  /**
   * True if the edge `u -> v` exists. O(deg(u)).
   * @param {number} u
   * @param {number} v
   * @returns {boolean}
   * @throws {RangeError} on an out-of-range vertex
   */
  hasEdge(u, v) {
    this.#checkPair(u, v);
    return this.#adjacency[u].includes(v);
  }

  /**
   * Neighbours of `u` (out-neighbours when directed), ascending. O(deg log deg).
   * @param {number} u
   * @returns {number[]}
   * @throws {RangeError} on an out-of-range vertex
   */
  neighbors(u) {
    checkGraphVertex(u, this.#adjacency.length);
    return [...this.#adjacency[u]].sort((a, b) => a - b);
  }

  /**
   * Undirected: number of neighbours. Directed: out-degree. O(1).
   * @param {number} u
   * @returns {number}
   * @throws {RangeError} on an out-of-range vertex
   */
  degree(u) {
    checkGraphVertex(u, this.#adjacency.length);
    return this.#adjacency[u].length;
  }

  /**
   * Directed: number of edges INTO `u`, which a list does not store, so we scan
   * every list: O(V + E). Undirected: same as `degree(u)`.
   * @param {number} u
   * @returns {number}
   * @throws {RangeError} on an out-of-range vertex
   */
  inDegree(u) {
    checkGraphVertex(u, this.#adjacency.length);
    if (!this.#directed) return this.degree(u);
    let count = 0;
    for (const list of this.#adjacency) if (list.includes(u)) count += 1;
    return count;
  }

  /**
   * Every edge as `[u, v]`, sorted lexicographically; an undirected edge is
   * listed once, with `u < v`. O(V + E log E).
   * @returns {Array<[number, number]>}
   */
  edges() {
    /** @type {Array<[number, number]>} */
    const out = [];
    for (let u = 0; u < this.#adjacency.length; u += 1) {
      for (const v of this.neighbors(u)) {
        if (this.#directed || u < v) out.push([u, v]);
      }
    }
    return out; // u ascending, and each u's neighbours ascending: already sorted
  }

  /**
   * Number of vertices. O(1).
   * @returns {number}
   */
  vertexCount() {
    return this.#adjacency.length;
  }

  /**
   * Number of edges (an undirected edge counts once). O(1).
   * @returns {number}
   */
  edgeCount() {
    return this.#edgeCount;
  }

  /**
   * True for a directed graph. O(1).
   * @returns {boolean}
   */
  isDirected() {
    return this.#directed;
  }

  /**
   * @param {number} u
   * @param {number} v
   */
  #checkPair(u, v) {
    checkGraphVertex(u, this.#adjacency.length);
    checkGraphVertex(v, this.#adjacency.length);
  }

  /**
   * Removes `value` from `list` in place.
   * @param {number[]} list
   * @param {number} value
   * @returns {boolean} true if it was there
   */
  static #removeFrom(list, value) {
    const index = list.indexOf(value);
    if (index === -1) return false;
    list.splice(index, 1);
    return true;
  }
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link AdjacencyListGraph} and the `AdjacencyMatrixGraph` variant in this
 * folder, built from the same edges so they answer the same questions: undirected and directed
 * graphs, degrees, edge removal, and the errors for a bad vertex and a self-loop.
 *
 * Run from `dsa/nodejs`: `node datastructures/graph/adjacency-list-graph.js`
 *
 * @returns {Promise<void>}
 */
async function main() {
  // Loaded lazily so importing this module never loads the matrix lesson.
  const { AdjacencyMatrixGraph } = await import('./adjacency-matrix-graph.js');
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

  const edges = [[0, 1], [0, 2], [1, 2], [2, 3]];
  for (const [title, graph] of [
    ['Graph (adjacency list)', new AdjacencyListGraph(4)],
    ['Graph (adjacency matrix)', new AdjacencyMatrixGraph(4)],
  ]) {
    console.log(`== ${title} ==`);
    for (const [u, v] of edges) graph.addEdge(u, v);
    console.log(`undirected, addEdge ${show(edges)} -> ${graph.vertexCount()} vertices, ${graph.edgeCount()} edges`);
    run('addEdge(1, 0) again (same undirected edge)', () => graph.addEdge(1, 0));
    run('neighbors(2), degree(2)', () => [graph.neighbors(2), graph.degree(2)]);
    run('hasEdge(3, 2), hasEdge(0, 3)', () => [graph.hasEdge(3, 2), graph.hasEdge(0, 3)]);
    run('removeEdge(0, 2), then edges()', () => [graph.removeEdge(0, 2), graph.edges()]);
    run('neighbors(9)', () => graph.neighbors(9));
    run('addEdge(1, 1) (self-loop)', () => graph.addEdge(1, 1));
  }
  // The list costs O(V + E) memory and lists neighbours fast; the matrix costs O(V^2) but
  // answers hasEdge in O(1). Directed graphs distinguish out-degree from in-degree:
  const directed = new AdjacencyListGraph(3, true);
  directed.addEdge(0, 2);
  directed.addEdge(1, 2);
  console.log('== Directed graph (adjacency list) ==');
  run('edges 0->2, 1->2: degree(2) (out), inDegree(2)', () => [directed.degree(2), directed.inDegree(2)]);
  run('hasEdge(2, 0) (wrong direction)', () => directed.hasEdge(2, 0));
  run('edge case: new AdjacencyListGraph(0).edges()', () => new AdjacencyListGraph(0).edges());
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
