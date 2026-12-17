/**
 * AVL tree: a binary search tree that keeps itself balanced, so every
 * operation is O(log n) whatever the insertion order (a plain BST degenerates
 * into a linked list on sorted input).
 *
 * Every node stores its HEIGHT (leaf = 1). The balance factor is
 * `balance(n) = height(left) - height(right)`, and the AVL invariant is
 * `|balance| <= 1` at every node. That alone bounds the height by about
 * 1.44 * log2(n), because the sparsest AVL tree of height h is a Fibonacci tree.
 *
 * Insert and remove are recursive. On the way back up, every node on the path
 * recomputes its height and, if its balance reached +2 or -2, is fixed by one
 * or two rotations:
 *
 * - `balance > 1` (left-heavy): if the left child leans RIGHT (`balance < 0`,
 *   the "LR" case) rotate left at the left child first; then rotate right.
 * - `balance < -1` (right-heavy): if the right child leans LEFT (`balance > 0`,
 *   "RL") rotate right at the right child first; then rotate left.
 *
 * A child with balance 0 (only possible after a removal) gets a SINGLE rotation:
 * a double rotation there would leave the tree unbalanced again.
 *
 * Removing a node with two children copies its in-order SUCCESSOR (the minimum
 * of its right subtree) into it and then removes the successor from the right
 * subtree, exactly like the BST lesson.
 *
 * Recursion depth is the tree height, about 1.44 * log2(n): no stack risk.
 *
 * @module datastructures/balancedtree/avl-tree
 *
 * @author Animesh Kumar Dubey
 */
import { EmptyCollectionError } from '../errors.js';

/** One node; `height` is the number of nodes on the longest path down (leaf = 1). */
class AvlNode {
  /** @param {number} value */
  constructor(value) {
    /** @type {number} */
    this.value = value;
    /** @type {AvlNode|null} */
    this.left = null;
    /** @type {AvlNode|null} */
    this.right = null;
    /** @type {number} */
    this.height = 1;
  }
}

/**
 * Height of a possibly empty subtree.
 * @param {AvlNode|null} node
 * @returns {number}
 */
const heightOf = (node) => (node === null ? 0 : node.height);

/**
 * Balance factor `height(left) - height(right)`.
 * @param {AvlNode} node
 * @returns {number}
 */
const balanceOf = (node) => heightOf(node.left) - heightOf(node.right);

/**
 * Recomputes `node.height` from its children (which must already be correct).
 * @param {AvlNode} node
 */
const updateHeight = (node) => {
  node.height = 1 + Math.max(heightOf(node.left), heightOf(node.right));
};

/**
 * Self-balancing BST of distinct numbers.
 *
 * | operation                       | time      |
 * |---------------------------------|-----------|
 * | insert / remove / contains      | O(log n)  |
 * | min / max                       | O(log n)  |
 * | height / size                   | O(1)      |
 * | inorder / preorder / validate   | O(n)      |
 */
export class AvlTree {
  /** @type {AvlNode|null} */
  #root = null;
  #size = 0;

  /**
   * Builds a tree by inserting the values in order (duplicates skipped). O(n log n).
   * @param {Iterable<number>} values
   * @returns {AvlTree}
   */
  static from(values) {
    const tree = new AvlTree();
    for (const value of values) tree.insert(value);
    return tree;
  }

  /**
   * Inserts `value`, rebalancing on the way back up. O(log n).
   * @param {number} value
   * @returns {boolean} false if it was already present (tree unchanged)
   */
  insert(value) {
    let added = false;
    /** @param {AvlNode|null} node @returns {AvlNode} */
    const insertInto = (node) => {
      if (node === null) {
        added = true;
        return new AvlNode(value);
      }
      if (value === node.value) return node;
      if (value < node.value) node.left = insertInto(node.left);
      else node.right = insertInto(node.right);
      return this.#rebalance(node);
    };
    this.#root = insertInto(this.#root);
    if (added) this.#size += 1;
    return added;
  }

  /**
   * Removes `value`, rebalancing on the way back up. O(log n).
   * @param {number} value
   * @returns {boolean} true if it was present
   */
  remove(value) {
    let removed = false;
    /**
     * @param {AvlNode|null} node
     * @param {number} target
     * @returns {AvlNode|null}
     */
    const removeFrom = (node, target) => {
      if (node === null) return null;
      if (target < node.value) {
        node.left = removeFrom(node.left, target);
      } else if (target > node.value) {
        node.right = removeFrom(node.right, target);
      } else {
        removed = true;
        if (node.left === null) return node.right; // 0 or 1 child: splice it out
        if (node.right === null) return node.left;
        // Two children: copy the successor, then delete it from the right subtree.
        let successor = node.right;
        while (successor.left !== null) successor = successor.left;
        node.value = successor.value;
        node.right = removeFrom(node.right, successor.value);
      }
      return this.#rebalance(node);
    };
    this.#root = removeFrom(this.#root, value);
    if (removed) this.#size -= 1;
    return removed;
  }

  /**
   * True if `value` is stored. O(log n).
   * @param {number} value
   * @returns {boolean}
   */
  contains(value) {
    let node = this.#root;
    while (node !== null) {
      if (value === node.value) return true;
      node = value < node.value ? node.left : node.right;
    }
    return false;
  }

  /**
   * Number of stored values. O(1).
   * @returns {number}
   */
  size() {
    return this.#size;
  }

  /**
   * Nodes on the longest root-to-leaf path; empty tree 0. O(1): read from the root.
   * Always below `1.4405 * log2(n + 2) - 0.3277`.
   * @returns {number}
   */
  height() {
    return heightOf(this.#root);
  }

  /**
   * Smallest value. O(log n).
   * @returns {number}
   * @throws {EmptyCollectionError} if the tree is empty
   */
  min() {
    let node = this.#requireRoot('min');
    while (node.left !== null) node = node.left;
    return node.value;
  }

  /**
   * Largest value. O(log n).
   * @returns {number}
   * @throws {EmptyCollectionError} if the tree is empty
   */
  max() {
    let node = this.#requireRoot('max');
    while (node.right !== null) node = node.right;
    return node.value;
  }

  /**
   * Values in ascending order. O(n).
   * @returns {number[]}
   */
  inorder() {
    /** @type {number[]} */
    const out = [];
    /** @param {AvlNode|null} node */
    const walk = (node) => {
      if (node === null) return;
      walk(node.left);
      out.push(node.value);
      walk(node.right);
    };
    walk(this.#root);
    return out;
  }

  /**
   * Values in preorder (root first). Together with `inorder` it pins down the
   * exact shape, which is how the fixtures check the rotations. O(n).
   * @returns {number[]}
   */
  preorder() {
    /** @type {number[]} */
    const out = [];
    /** @param {AvlNode|null} node */
    const walk = (node) => {
      if (node === null) return;
      out.push(node.value);
      walk(node.left);
      walk(node.right);
    };
    walk(this.#root);
    return out;
  }

  /**
   * Checks every invariant from scratch: strict BST order, every stored height
   * correct, every `|balance| <= 1`, and the node count equal to `size()`.
   * Always true for a correct implementation; useful in tests. O(n).
   * @returns {boolean}
   */
  validate() {
    let count = 0;
    /**
     * @param {AvlNode|null} node
     * @param {number} low exclusive
     * @param {number} high exclusive
     * @returns {number} true height of the subtree, or -1 if an invariant fails
     */
    const check = (node, low, high) => {
      if (node === null) return 0;
      count += 1;
      if (!(node.value > low && node.value < high)) return -1;
      const left = check(node.left, low, node.value);
      const right = check(node.right, node.value, high);
      if (left < 0 || right < 0 || Math.abs(left - right) > 1) return -1;
      const height = 1 + Math.max(left, right);
      return height === node.height ? height : -1;
    };
    return check(this.#root, -Infinity, Infinity) >= 0 && count === this.#size;
  }

  /**
   * Restores the AVL invariant at `node` (whose subtrees are already AVL trees
   * of heights differing by at most 2) and returns the new subtree root.
   * @param {AvlNode} node
   * @returns {AvlNode}
   */
  #rebalance(node) {
    updateHeight(node);
    const balance = balanceOf(node);
    if (balance > 1) {
      const left = /** @type {AvlNode} */ (node.left);
      if (balanceOf(left) < 0) node.left = AvlTree.#rotateLeft(left); // LR: make it LL
      return AvlTree.#rotateRight(node); // LL
    }
    if (balance < -1) {
      const right = /** @type {AvlNode} */ (node.right);
      if (balanceOf(right) > 0) node.right = AvlTree.#rotateRight(right); // RL: make it RR
      return AvlTree.#rotateLeft(node); // RR
    }
    return node;
  }

  /**
   * Right rotation at `node`: its left child becomes the subtree root.
   * ```
   *       node            pivot
   *       /   \           /   \
   *    pivot   C   ->    A    node
   *    /   \                  /   \
   *   A     B                B     C
   * ```
   * Heights are updated BOTTOM-UP: `node` (now the lower node) first, then
   * `pivot`, whose height depends on it.
   * @param {AvlNode} node
   * @returns {AvlNode}
   */
  static #rotateRight(node) {
    const pivot = /** @type {AvlNode} */ (node.left);
    node.left = pivot.right;
    pivot.right = node;
    updateHeight(node);
    updateHeight(pivot);
    return pivot;
  }

  /**
   * Left rotation at `node`: mirror image of {@link AvlTree.#rotateRight}.
   * @param {AvlNode} node
   * @returns {AvlNode}
   */
  static #rotateLeft(node) {
    const pivot = /** @type {AvlNode} */ (node.right);
    node.right = pivot.left;
    pivot.left = node;
    updateHeight(node);
    updateHeight(pivot);
    return pivot;
  }

  /**
   * @param {string} operation
   * @returns {AvlNode}
   */
  #requireRoot(operation) {
    if (this.#root === null) throw new EmptyCollectionError(`${operation} on an empty tree`);
    return this.#root;
  }
}
