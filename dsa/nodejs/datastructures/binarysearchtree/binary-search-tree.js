/**
 * Unbalanced binary search tree (BST) of numbers.
 *
 * BST property (the invariant every method preserves): for every node, all
 * values in its left subtree are smaller and all values in its right subtree
 * are larger. Duplicates are rejected, so "smaller"/"larger" are strict.
 *
 * Because the tree is not balanced, its shape depends on insertion order:
 * random order gives height ~ O(log n), sorted order degenerates into a linked
 * list of height n. For that reason every method here is ITERATIVE: a recursive
 * walk over a 20 000-node degenerate tree would overflow the call stack.
 *
 * @module datastructures/binarysearchtree/binary-search-tree
 *
 * @author Animesh Kumar Dubey
 */
import { EmptyCollectionError } from '../errors.js';

/** One tree node. */
class TreeNode {
  /** @param {number} value */
  constructor(value) {
    /** @type {number} */
    this.value = value;
    /** @type {TreeNode|null} */
    this.left = null;
    /** @type {TreeNode|null} */
    this.right = null;
  }
}

/**
 * Binary search tree. `h` is the height (log n when balanced, n when degenerate).
 *
 * | operation                     | time  |
 * |-------------------------------|-------|
 * | insert / contains / remove    | O(h)  |
 * | min / max                     | O(h)  |
 * | height / inorder / preorder   | O(n)  |
 * | size                          | O(1)  |
 */
export class BinarySearchTree {
  /** @type {TreeNode|null} */
  #root = null;
  #size = 0;

  /**
   * Builds a tree by inserting the values in order (duplicates are skipped).
   * @param {Iterable<number>} values
   * @returns {BinarySearchTree}
   */
  static from(values) {
    const tree = new BinarySearchTree();
    for (const value of values) tree.insert(value);
    return tree;
  }

  /**
   * Inserts `value`. O(h).
   * @param {number} value
   * @returns {boolean} false if the value was already present (tree unchanged)
   */
  insert(value) {
    const node = new TreeNode(value);
    if (this.#root === null) {
      this.#root = node;
      this.#size = 1;
      return true;
    }
    let current = this.#root;
    for (;;) {
      if (value === current.value) return false;
      if (value < current.value) {
        if (current.left === null) {
          current.left = node;
          break;
        }
        current = current.left;
      } else {
        if (current.right === null) {
          current.right = node;
          break;
        }
        current = current.right;
      }
    }
    this.#size += 1;
    return true;
  }

  /**
   * True if `value` is stored. O(h).
   * @param {number} value
   * @returns {boolean}
   */
  contains(value) {
    let current = this.#root;
    while (current !== null) {
      if (value === current.value) return true;
      current = value < current.value ? current.left : current.right;
    }
    return false;
  }

  /**
   * Removes `value` if present. O(h).
   *
   * Three cases:
   * 1. leaf: unlink it;
   * 2. one child: the child takes the node's place;
   * 3. two children: copy the in-order successor (smallest value of the right
   *    subtree) into the node, then delete the successor, which has no left
   *    child and therefore falls into case 1 or 2.
   *
   * @param {number} value
   * @returns {boolean} true if a node was removed
   */
  remove(value) {
    /** @type {TreeNode|null} */
    let parent = null;
    let target = this.#root;
    while (target !== null && target.value !== value) {
      parent = target;
      target = value < target.value ? target.left : target.right;
    }
    if (target === null) return false;

    if (target.left !== null && target.right !== null) {
      // Case 3: find the successor and its parent, then reduce to case 1/2.
      let successorParent = target;
      let successor = target.right;
      while (successor.left !== null) {
        successorParent = successor;
        successor = successor.left;
      }
      target.value = successor.value;
      parent = successorParent;
      target = successor;
    }

    // Now `target` has at most one child.
    const child = target.left !== null ? target.left : target.right;
    if (parent === null) {
      this.#root = child;
    } else if (parent.left === target) {
      parent.left = child;
    } else {
      parent.right = child;
    }
    this.#size -= 1;
    return true;
  }

  /**
   * Smallest value: keep going left. O(h).
   * @returns {number}
   * @throws {EmptyCollectionError} if the tree is empty
   */
  min() {
    let node = this.#requireRoot('min');
    while (node.left !== null) node = node.left;
    return node.value;
  }

  /**
   * Largest value: keep going right. O(h).
   * @returns {number}
   * @throws {EmptyCollectionError} if the tree is empty
   */
  max() {
    let node = this.#requireRoot('max');
    while (node.right !== null) node = node.right;
    return node.value;
  }

  /**
   * Number of nodes on the longest root-to-leaf path (empty tree = 0, single node = 1).
   * Computed level by level (breadth-first) to avoid deep recursion. O(n).
   * @returns {number}
   */
  height() {
    let level = this.#root === null ? [] : [this.#root];
    let height = 0;
    while (level.length > 0) {
      height += 1;
      /** @type {TreeNode[]} */
      const next = [];
      for (const node of level) {
        if (node.left !== null) next.push(node.left);
        if (node.right !== null) next.push(node.right);
      }
      level = next;
    }
    return height;
  }

  /**
   * Number of stored values. O(1).
   * @returns {number}
   */
  size() {
    return this.#size;
  }

  /**
   * Values in ascending order (left, node, right), using an explicit stack. O(n).
   * @returns {number[]}
   */
  inorder() {
    const out = [];
    /** @type {TreeNode[]} */
    const stack = [];
    let current = this.#root;
    while (current !== null || stack.length > 0) {
      // Slide as far left as possible, remembering the path back up.
      while (current !== null) {
        stack.push(current);
        current = current.left;
      }
      const node = /** @type {TreeNode} */ (stack.pop());
      out.push(node.value);
      current = node.right;
    }
    return out;
  }

  /**
   * Values in pre-order (node, left, right), using an explicit stack. O(n).
   * Pre-order is the order that rebuilds the exact same tree when re-inserted.
   * @returns {number[]}
   */
  preorder() {
    const out = [];
    const stack = this.#root === null ? [] : [this.#root];
    while (stack.length > 0) {
      const node = /** @type {TreeNode} */ (stack.pop());
      out.push(node.value);
      // Push right first so that left is popped (visited) first.
      if (node.right !== null) stack.push(node.right);
      if (node.left !== null) stack.push(node.left);
    }
    return out;
  }

  /**
   * @param {string} operation
   * @returns {TreeNode}
   */
  #requireRoot(operation) {
    if (this.#root === null) throw new EmptyCollectionError(`${operation} on an empty tree`);
    return this.#root;
  }
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link BinarySearchTree}: inserts (duplicates ignored), traversals, search,
 * min/max, height, deleting a node with two children, and the errors on an empty tree.
 *
 * Run from `dsa/nodejs`: `node datastructures/binarysearchtree/binary-search-tree.js`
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

  console.log('== Binary search tree ==');
  //         50
  //       /    \
  //     30      70
  //    /  \    /  \
  //   20  40  60  80
  const tree = BinarySearchTree.from([50, 30, 70, 20, 40, 60, 80]);
  console.log(`from [50, 30, 70, 20, 40, 60, 80] -> inorder ${show(tree.inorder())} (sorted)`);
  console.log(`preorder -> ${show(tree.preorder())} (size ${tree.size()}, height ${tree.height()})`);
  run('insert(40) again (duplicate)', () => tree.insert(40));
  run('contains(60), contains(65)', () => [tree.contains(60), tree.contains(65)]);
  run('min(), max()', () => [tree.min(), tree.max()]);
  // Two children: copy the in-order successor (60) up, then delete it from the right subtree.
  run('remove(50) (root with two children)', () => tree.remove(50));
  console.log(`after remove -> preorder ${show(tree.preorder())}`);
  run('edge case: remove(99) (absent)', () => tree.remove(99));
  run('min() on an empty tree', () => new BinarySearchTree().min());
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
