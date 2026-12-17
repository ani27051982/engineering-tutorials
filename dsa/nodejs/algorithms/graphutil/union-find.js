/**
 * Union-find (disjoint-set forest) used by Kruskal's MST and by cycle checks.
 * Support code, not a lesson: the full disjoint-set lesson lives in
 * `datastructures/disjointset/`. This copy keeps the graph lessons independent
 * of that topic and is NOT re-exported by `algorithms/index.js`, so its name
 * can never clash with the data-structure lesson.
 *
 * @module algorithms/graphutil/union-find
 *
 * @author Animesh Kumar Dubey
 */
import { checkVertex, checkVertexCount } from './adjacency.js';

/**
 * Disjoint sets over the elements `0 .. n-1` with union by rank and path halving.
 *
 * Invariant: `parent[x] === x` exactly for the representative (root) of x's set;
 * `rank[r]` is an upper bound on the height of the tree rooted at `r`.
 * Union by rank keeps every tree O(log n) high; path halving flattens trees as
 * we walk them, so a sequence of m operations costs O(m α(n)), where α (the
 * inverse Ackermann function) is below 5 for any realistic n.
 *
 * | operation | time (amortized) |
 * |-----------|------------------|
 * | find      | O(α(n))          |
 * | union     | O(α(n))          |
 * | connected | O(α(n))          |
 */
export class UnionFind {
  /** @type {number[]} */
  #parent;

  /** @type {number[]} */
  #rank;

  /** @type {number} */
  #sets;

  /**
   * Creates `n` singleton sets `{0}, {1}, ..., {n-1}`.
   * @param {number} n element count
   * @throws {RangeError} if `n` is not a non-negative integer
   */
  constructor(n) {
    checkVertexCount(n);
    this.#parent = Array.from({ length: n }, (_, i) => i);
    this.#rank = new Array(n).fill(0);
    this.#sets = n;
  }

  /**
   * Representative of the set containing `x`. Halves the path on the way up
   * (every visited node is re-pointed to its grandparent).
   * @param {number} x element
   * @returns {number} root of x's tree
   * @throws {RangeError} if `x` is not an element
   */
  find(x) {
    checkVertex(this.#parent.length, x);
    const parent = this.#parent;
    while (parent[x] !== x) {
      parent[x] = parent[parent[x]];
      x = parent[x];
    }
    return x;
  }

  /**
   * Merges the sets of `a` and `b`. The shallower tree hangs below the deeper one.
   * @param {number} a
   * @param {number} b
   * @returns {boolean} true if two different sets were merged, false if already together
   * @throws {RangeError} if `a` or `b` is not an element
   */
  union(a, b) {
    let rootA = this.find(a);
    let rootB = this.find(b);
    if (rootA === rootB) return false;
    if (this.#rank[rootA] < this.#rank[rootB]) [rootA, rootB] = [rootB, rootA];
    this.#parent[rootB] = rootA;
    // Two trees of equal rank make one that is exactly one level taller.
    if (this.#rank[rootA] === this.#rank[rootB]) this.#rank[rootA] += 1;
    this.#sets -= 1;
    return true;
  }

  /**
   * Whether `a` and `b` are in the same set.
   * @param {number} a
   * @param {number} b
   * @returns {boolean}
   */
  connected(a, b) {
    return this.find(a) === this.find(b);
  }

  /**
   * Number of disjoint sets.
   * @returns {number}
   */
  setCount() {
    return this.#sets;
  }
}
