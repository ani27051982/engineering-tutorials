/**
 * Disjoint-set forest (union-find) over the elements `0..n-1`.
 *
 * Each set is a tree whose ROOT is the set's representative; `parent[x]` points
 * one step towards the root, and a root is its own parent. Two elements are in
 * the same set exactly when `find` gives them the same root.
 *
 * Two classic tricks keep the trees almost flat, giving O(α(n)) amortized per
 * operation (α, the inverse Ackermann function, is below 5 for any n that fits
 * in memory):
 *
 * - UNION BY RANK: `rank` is an upper bound on a tree's height. Hang the root
 *   of LOWER rank under the root of higher rank, so heights grow only when two
 *   equal-rank trees meet. Exact rule (it decides which root `find` returns):
 *   ```
 *   rank[ra] < rank[rb]  -> parent[ra] = rb
 *   rank[ra] > rank[rb]  -> parent[rb] = ra
 *   tie                  -> parent[rb] = ra; rank[ra] += 1   (the FIRST argument's root wins)
 *   ```
 *   Ranks change only on a tie, and never decrease.
 * - PATH COMPRESSION: after `find(x)` walks to the root, every node on the way
 *   is re-pointed straight at the root, so the next `find` is one step. This
 *   never changes WHICH node is the root.
 *
 * @module datastructures/disjointset/disjoint-set
 *
 * @author Animesh Kumar Dubey
 */

/**
 * Union-find with union by rank and full path compression.
 *
 * | operation                              | time                 |
 * |----------------------------------------|----------------------|
 * | find / union / connected / sizeOf      | O(α(n)) amortized    |
 * | count                                  | O(1)                 |
 * | groups                                 | O(n α(n))            |
 * | space                                  | O(n)                 |
 */
export class DisjointSet {
  /** @type {Int32Array} parent pointer of every element; a root points to itself */
  #parent;
  /** @type {Int32Array} rank of every ROOT (meaningless for non-roots) */
  #rank;
  /** @type {Int32Array} number of elements of every ROOT's set */
  #setSize;
  #count;

  /**
   * Starts with `n` singleton sets `{0}, {1}, ..., {n-1}`. O(n).
   * @param {number} n
   * @throws {RangeError} if `n` is negative or not an integer
   */
  constructor(n) {
    if (!Number.isInteger(n) || n < 0) throw new RangeError(`element count must be an integer >= 0, got ${n}`);
    this.#parent = Int32Array.from({ length: n }, (_, i) => i);
    this.#rank = new Int32Array(n);
    this.#setSize = new Int32Array(n).fill(1);
    this.#count = n;
  }

  /**
   * Representative (root) of `x`'s set, compressing the path on the way. O(α(n)) amortized.
   * @param {number} x
   * @returns {number}
   * @throws {RangeError} if `x` is out of range
   */
  find(x) {
    this.#check(x);
    // Pass 1: find the root. Pass 2: point every node on the path at it.
    let root = x;
    while (this.#parent[root] !== root) root = this.#parent[root];
    let node = x;
    while (node !== root) {
      const next = this.#parent[node];
      this.#parent[node] = root;
      node = next;
    }
    return root;
  }

  /**
   * Merges the sets of `a` and `b` using union by rank (see the module comment).
   * O(α(n)) amortized.
   * @param {number} a
   * @param {number} b
   * @returns {boolean} true if two sets were merged, false if already together
   * @throws {RangeError} if `a` or `b` is out of range
   */
  union(a, b) {
    const ra = this.find(a);
    const rb = this.find(b);
    if (ra === rb) return false; // same set: nothing changes, count included
    if (this.#rank[ra] < this.#rank[rb]) {
      this.#attach(ra, rb);
    } else if (this.#rank[ra] > this.#rank[rb]) {
      this.#attach(rb, ra);
    } else {
      this.#attach(rb, ra); // tie: the first argument's root stays root...
      this.#rank[ra] += 1; // ...and only now does a tree get taller
    }
    this.#count -= 1;
    return true;
  }

  /**
   * True if `a` and `b` are in the same set. O(α(n)) amortized.
   * @param {number} a
   * @param {number} b
   * @returns {boolean}
   * @throws {RangeError} if `a` or `b` is out of range
   */
  connected(a, b) {
    return this.find(a) === this.find(b);
  }

  /**
   * Number of disjoint sets. O(1).
   * @returns {number}
   */
  count() {
    return this.#count;
  }

  /**
   * Number of elements in `x`'s set. O(α(n)) amortized.
   * @param {number} x
   * @returns {number}
   * @throws {RangeError} if `x` is out of range
   */
  sizeOf(x) {
    return this.#setSize[this.find(x)];
  }

  /**
   * Every set as an ascending list, sets ordered by their smallest element.
   * Scanning `x` upwards does both orderings for free: each set is created when
   * its smallest element is met, and later elements are appended in order.
   * O(n α(n)).
   * @returns {number[][]}
   */
  groups() {
    /** @type {Map<number, number[]>} root -> members */
    const byRoot = new Map();
    for (let x = 0; x < this.#parent.length; x += 1) {
      const root = this.find(x);
      const members = byRoot.get(root);
      if (members === undefined) byRoot.set(root, [x]);
      else members.push(x);
    }
    return [...byRoot.values()];
  }

  /**
   * Hangs root `child` under root `parent`.
   * @param {number} child
   * @param {number} parent
   */
  #attach(child, parent) {
    this.#parent[child] = parent;
    this.#setSize[parent] += this.#setSize[child];
  }

  /** @param {number} x */
  #check(x) {
    if (!Number.isInteger(x) || x < 0 || x >= this.#parent.length) {
      throw new RangeError(`element ${x} out of range [0, ${this.#parent.length})`);
    }
  }
}
