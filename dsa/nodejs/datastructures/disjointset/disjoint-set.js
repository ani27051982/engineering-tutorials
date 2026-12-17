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

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link DisjointSet}: unions that merge groups, connectivity queries, set
 * sizes and counts, the canonical group listing, and the errors for bad elements.
 *
 * Run from `dsa/nodejs`: `node datastructures/disjointset/disjoint-set.js`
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

  console.log('== Disjoint set (union-find) ==');
  const ds = new DisjointSet(6);
  console.log(`new DisjointSet(6) -> count ${ds.count()}, groups ${show(ds.groups())}`);
  // Union by rank keeps trees shallow; path compression flattens them on every find.
  run('union(0, 1), union(1, 2), union(3, 4)', () => [ds.union(0, 1), ds.union(1, 2), ds.union(3, 4)]);
  run('union(0, 2) (already together)', () => ds.union(0, 2));
  run('connected(0, 2), connected(0, 3)', () => [ds.connected(0, 2), ds.connected(0, 3)]);
  run('sizeOf(1), count()', () => [ds.sizeOf(1), ds.count()]);
  run('find(2) === find(0) (same representative)', () => ds.find(2) === ds.find(0));
  run('groups()', () => ds.groups());
  run('edge case: new DisjointSet(0).count()', () => new DisjointSet(0).count());
  run('find(6) (out of range)', () => ds.find(6));
  run('new DisjointSet(-1)', () => new DisjointSet(-1));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
