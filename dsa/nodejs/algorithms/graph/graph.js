/**
 * Graph stored as adjacency lists, with BFS, DFS, Dijkstra and topological sort.
 *
 * Vertices are the integers `0 .. n-1`. `adjacency[u]` is a list of
 * `{ to, weight }` edges kept in INSERTION ORDER; traversal orders depend on it,
 * which is what lets every language in this repo produce identical results.
 * An undirected edge is stored twice (u→v and v→u) at the moment it is added.
 *
 * @module algorithms/graph/graph
 */
import { Queue } from '../../datastructures/queue/queue.js';
import { MinHeap } from './min-heap.js';

/**
 * @typedef {object} Edge
 * @property {number} to     destination vertex
 * @property {number} weight edge weight (1 when not given)
 */

/** Distance reported by {@link Graph#dijkstra} for unreachable vertices. */
export const UNREACHABLE = -1;

/**
 * Directed or undirected weighted graph on vertices `0 .. n-1`.
 * Space O(V + E).
 */
export class Graph {
  /** @type {Edge[][]} */
  #adjacency;
  #directed;
  #hasNegativeWeight = false;

  /**
   * @param {number} vertexCount number of vertices `n` (ids `0 .. n-1`)
   * @param {boolean} [directed=false]
   * @throws {RangeError} if `vertexCount` is not a non-negative integer
   */
  constructor(vertexCount, directed = false) {
    if (!Number.isInteger(vertexCount) || vertexCount < 0) {
      throw new RangeError(`vertex count must be a non-negative integer, got ${vertexCount}`);
    }
    this.#adjacency = Array.from({ length: vertexCount }, () => []);
    this.#directed = directed;
  }

  /**
   * Builds a graph from an edge list `[[u, v], [u, v, w], ...]` (the fixture format).
   * @param {number} vertexCount
   * @param {ReadonlyArray<readonly number[]>} edges
   * @param {boolean} [directed=false]
   * @returns {Graph}
   */
  static fromEdges(vertexCount, edges, directed = false) {
    const graph = new Graph(vertexCount, directed);
    for (const [u, v, w = 1] of edges) graph.addEdge(u, v, w);
    return graph;
  }

  /**
   * Number of vertices.
   * @returns {number}
   */
  vertexCount() {
    return this.#adjacency.length;
  }

  /**
   * True for a directed graph.
   * @returns {boolean}
   */
  isDirected() {
    return this.#directed;
  }

  /**
   * Adds an edge. O(1).
   * @param {number} u source vertex
   * @param {number} v destination vertex
   * @param {number} [weight=1]
   * @returns {void}
   * @throws {RangeError} if a vertex id is out of range
   */
  addEdge(u, v, weight = 1) {
    this.#checkVertex(u);
    this.#checkVertex(v);
    if (weight < 0) this.#hasNegativeWeight = true;
    this.#adjacency[u].push({ to: v, weight });
    if (!this.#directed) this.#adjacency[v].push({ to: u, weight });
  }

  /**
   * Outgoing edges of `u` in insertion order (a copy, so callers cannot corrupt the graph).
   * @param {number} u
   * @returns {Edge[]}
   */
  neighbors(u) {
    this.#checkVertex(u);
    return this.#adjacency[u].map((edge) => ({ ...edge }));
  }

  /**
   * Breadth-first search: visits vertices in order of hop distance from `source`.
   * Uses the tutorial circular-buffer {@link Queue} (FIFO is what makes it "breadth" first).
   * A vertex is marked seen when it is ENQUEUED, not when dequeued, so it is queued once.
   * Time O(V + E), space O(V).
   * @param {number} source
   * @returns {number[]} visit order of every vertex reachable from `source`
   */
  bfs(source) {
    this.#checkVertex(source);
    const seen = new Array(this.vertexCount()).fill(false);
    const order = [];
    const queue = new Queue();
    seen[source] = true;
    queue.enqueue(source);
    while (!queue.isEmpty()) {
      const u = queue.dequeue();
      order.push(u);
      for (const { to } of this.#adjacency[u]) {
        if (!seen[to]) {
          seen[to] = true;
          queue.enqueue(to);
        }
      }
    }
    return order;
  }

  /**
   * Depth-first search, recursive pre-order: record a vertex, then explore each
   * neighbour fully (in adjacency order) before the next one.
   * Time O(V + E), space O(V) for the recursion (depth can reach V on a long path).
   * @param {number} source
   * @returns {number[]} visit order of every vertex reachable from `source`
   */
  dfs(source) {
    this.#checkVertex(source);
    const seen = new Array(this.vertexCount()).fill(false);
    /** @type {number[]} */
    const order = [];
    const visit = (/** @type {number} */ u) => {
      seen[u] = true;
      order.push(u);
      for (const { to } of this.#adjacency[u]) {
        if (!seen[to]) visit(to);
      }
    };
    visit(source);
    return order;
  }

  /**
   * Dijkstra's single-source shortest paths with a binary heap ("lazy deletion":
   * a vertex may sit in the heap several times; stale entries are skipped on pop).
   * Time O((V + E) log V), space O(V + E).
   * @param {number} source
   * @returns {number[]} distance per vertex, {@link UNREACHABLE} (-1) when unreachable
   * @throws {RangeError} if the graph has a negative edge weight (Dijkstra would be wrong)
   */
  dijkstra(source) {
    this.#checkVertex(source);
    if (this.#hasNegativeWeight) throw new RangeError('dijkstra requires non-negative edge weights');
    const dist = new Array(this.vertexCount()).fill(Infinity);
    const done = new Array(this.vertexCount()).fill(false);
    /** @type {MinHeap<number>} */
    const heap = new MinHeap();
    dist[source] = 0;
    heap.push(0, source);
    while (heap.size() > 0) {
      const [d, u] = /** @type {[number, number]} */ (heap.pop());
      if (done[u]) continue; // stale entry: u was already settled with a smaller distance
      done[u] = true;
      for (const { to, weight } of this.#adjacency[u]) {
        const candidate = d + weight;
        if (candidate < dist[to]) {
          dist[to] = candidate;
          heap.push(candidate, to);
        }
      }
    }
    return dist.map((d) => (d === Infinity ? UNREACHABLE : d));
  }

  /**
   * Topological order by Kahn's algorithm: repeatedly take a vertex with no
   * remaining incoming edges. The FIFO queue is seeded with zero in-degree
   * vertices in ascending id, which makes the result deterministic.
   * Time O(V + E), space O(V).
   * @returns {number[]} a topological order, or `[]` if the graph has a cycle
   * @throws {TypeError} on an undirected graph (every edge would look like a cycle)
   */
  topologicalSort() {
    if (!this.#directed) throw new TypeError('topological sort needs a directed graph');
    const n = this.vertexCount();
    const inDegree = new Array(n).fill(0);
    for (const edges of this.#adjacency) {
      for (const { to } of edges) inDegree[to] += 1;
    }
    const queue = new Queue();
    for (let v = 0; v < n; v += 1) if (inDegree[v] === 0) queue.enqueue(v);

    const order = [];
    while (!queue.isEmpty()) {
      const u = queue.dequeue();
      order.push(u);
      for (const { to } of this.#adjacency[u]) {
        inDegree[to] -= 1;
        if (inDegree[to] === 0) queue.enqueue(to);
      }
    }
    // Vertices on a cycle never reach in-degree 0, so they are missing from `order`.
    return order.length === n ? order : [];
  }

  /** @param {number} v */
  #checkVertex(v) {
    if (!Number.isInteger(v) || v < 0 || v >= this.#adjacency.length) {
      throw new RangeError(`vertex ${v} out of range 0..${this.#adjacency.length - 1}`);
    }
  }
}
