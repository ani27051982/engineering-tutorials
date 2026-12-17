/**
 * Plain binary tree (NOT ordered: unlike a BST, values can sit anywhere),
 * built from a LeetCode-style level-order list with `null` holes.
 *
 * Level-order encoding, e.g. `[1, null, 2, 3]`:
 * - entry 0 is the root (`[]` or a `null` root is the empty tree);
 * - the nodes created so far are taken in FIFO order, and each one consumes the
 *   next TWO entries as its left and right child (`null` = no child);
 * - a `null` never gets children (so in `[1, null, 2, 3]` the 3 belongs to 2,
 *   not to the missing left child of 1);
 * - missing trailing entries count as `null`;
 * - entries left over once no node is waiting for children must all be `null`:
 *   a value there would have no parent, so the list is rejected.
 *
 * Traversals come in two flavours: recursive (the textbook definition, depth of
 * recursion = tree height) and iterative with an explicit stack (no call-stack
 * limit, which matters for a degenerate tree thousands of levels deep).
 * Everything else (size, height, mirror, LCA, serialization) is iterative.
 *
 * @module datastructures/binarytree/binary-tree
 *
 * @author Animesh Kumar Dubey
 */

/**
 * One node of the tree.
 * @template T
 */
class BinaryTreeNode {
  /** @param {T} value */
  constructor(value) {
    /** @type {T} */
    this.value = value;
    /** @type {BinaryTreeNode<T>|null} */
    this.left = null;
    /** @type {BinaryTreeNode<T>|null} */
    this.right = null;
  }
}

/**
 * Binary tree. `n` = number of nodes, `h` = height, `w` = maximum width.
 *
 * | operation                                   | time | extra space |
 * |---------------------------------------------|------|-------------|
 * | constructor / toLevelOrder / levelOrder     | O(n) | O(w)        |
 * | size / height / mirror                      | O(n) | O(w)        |
 * | pre/in/postorder (recursive or iterative)   | O(n) | O(h)        |
 * | lca                                         | O(n) | O(n)        |
 *
 * @template T
 */
export class BinaryTree {
  /** @type {BinaryTreeNode<T>|null} */
  #root;

  /**
   * Builds the tree from a level-order list with `null` holes. O(n).
   * @param {ReadonlyArray<T|null>} [levelOrder] e.g. `[1, 2, 3, null, 4]`; default empty
   * @throws {RangeError} if a value is left over with no parent (e.g. `[1, null, null, 5]`, `[null, 1]`)
   */
  constructor(levelOrder = []) {
    this.#root = BinaryTree.#build(levelOrder);
  }

  /**
   * Number of nodes. O(n): walks the tree breadth-first.
   * @returns {number}
   */
  size() {
    let count = 0;
    this.#breadthFirst(() => {
      count += 1;
    });
    return count;
  }

  /**
   * Nodes on the longest root-to-leaf path: empty 0, single node 1 (same
   * convention as the BST lesson). O(n): counts the levels of a BFS.
   * @returns {number}
   */
  height() {
    return this.levelOrder().length;
  }

  /**
   * Root, left subtree, right subtree. Recursive. O(n) time, O(h) stack.
   * @returns {T[]}
   */
  preorder() {
    /** @type {T[]} */
    const out = [];
    /** @param {BinaryTreeNode<T>|null} node */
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
   * Left subtree, root, right subtree. Recursive. O(n) time, O(h) stack.
   * @returns {T[]}
   */
  inorder() {
    /** @type {T[]} */
    const out = [];
    /** @param {BinaryTreeNode<T>|null} node */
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
   * Left subtree, right subtree, root. Recursive. O(n) time, O(h) stack.
   * @returns {T[]}
   */
  postorder() {
    /** @type {T[]} */
    const out = [];
    /** @param {BinaryTreeNode<T>|null} node */
    const walk = (node) => {
      if (node === null) return;
      walk(node.left);
      walk(node.right);
      out.push(node.value);
    };
    walk(this.#root);
    return out;
  }

  /**
   * Preorder with an explicit stack: pop a node, emit it, push the RIGHT child
   * first so the LEFT child is popped (visited) first. O(n) time, O(h) space.
   * @returns {T[]}
   */
  preorderIterative() {
    const out = [];
    const stack = this.#root === null ? [] : [this.#root];
    while (stack.length > 0) {
      const node = /** @type {BinaryTreeNode<T>} */ (stack.pop());
      out.push(node.value);
      if (node.right !== null) stack.push(node.right);
      if (node.left !== null) stack.push(node.left);
    }
    return out;
  }

  /**
   * Inorder with an explicit stack: slide down the left spine pushing every
   * node, pop one, emit it, then continue with its right subtree. O(n), O(h).
   * @returns {T[]}
   */
  inorderIterative() {
    const out = [];
    /** @type {BinaryTreeNode<T>[]} */
    const stack = [];
    let current = this.#root;
    while (current !== null || stack.length > 0) {
      while (current !== null) {
        stack.push(current);
        current = current.left;
      }
      const node = /** @type {BinaryTreeNode<T>} */ (stack.pop());
      out.push(node.value);
      current = node.right;
    }
    return out;
  }

  /**
   * Postorder with ONE explicit stack. A node may only be emitted once BOTH
   * subtrees are done, so we peek at the top of the stack: if it has a right
   * child that we have not just come back from, go into that right subtree
   * first; otherwise emit the node and remember it as `lastVisited`.
   * (Emitting the parent as soon as the left subtree is done is the classic
   * bug: the right subtree then comes out after its parent.) O(n), O(h).
   * @returns {T[]}
   */
  postorderIterative() {
    const out = [];
    /** @type {BinaryTreeNode<T>[]} */
    const stack = [];
    /** @type {BinaryTreeNode<T>|null} */
    let lastVisited = null;
    let current = this.#root;
    while (current !== null || stack.length > 0) {
      while (current !== null) {
        stack.push(current);
        current = current.left;
      }
      const top = stack[stack.length - 1];
      if (top.right !== null && top.right !== lastVisited) {
        current = top.right; // right subtree not done yet
      } else {
        out.push(top.value);
        lastVisited = /** @type {BinaryTreeNode<T>} */ (stack.pop());
      }
    }
    return out;
  }

  /**
   * Values level by level, top-down, each level left to right:
   * `[[1], [2, 3], [4]]`; empty tree `[]`. Breadth-first with a queue. O(n).
   * @returns {T[][]}
   */
  levelOrder() {
    /** @type {T[][]} */
    const levels = [];
    let level = this.#root === null ? [] : [this.#root];
    while (level.length > 0) {
      levels.push(level.map((node) => node.value));
      /** @type {BinaryTreeNode<T>[]} */
      const next = [];
      for (const node of level) {
        if (node.left !== null) next.push(node.left);
        if (node.right !== null) next.push(node.right);
      }
      level = next;
    }
    return levels;
  }

  /**
   * Mirrors the tree in place: swaps the left and right child of every node. O(n).
   * @returns {void}
   */
  mirror() {
    this.#breadthFirst((node) => {
      [node.left, node.right] = [node.right, node.left];
    });
  }

  /**
   * Inverse of the constructor: breadth-first, emit each node's value and a
   * `null` for each missing child of an existing node, then drop trailing
   * `null`s. `new BinaryTree(t.toLevelOrder())` rebuilds the same tree. O(n).
   * @returns {Array<T|null>}
   */
  toLevelOrder() {
    if (this.#root === null) return [];
    /** @type {Array<T|null>} */
    const out = [this.#root.value];
    this.#breadthFirst((node) => {
      out.push(node.left === null ? null : node.left.value);
      out.push(node.right === null ? null : node.right.value);
    });
    while (out.length > 0 && out[out.length - 1] === null) out.pop();
    return out;
  }

  /**
   * Lowest common ancestor: the deepest node that has both `a` and `b` in its
   * subtree. A node is its own ancestor, so `lca(x, x) === x` and
   * `lca(parent, child) === parent`. Each value is located by its FIRST
   * occurrence in preorder.
   *
   * Method: record the root-to-node path of both values, then walk the two
   * paths together; the last node they share is the answer. O(n).
   *
   * The popular one-pass recursive LCA returns "whichever node it found" when
   * only one value exists; here a missing value is an error instead.
   *
   * @param {T} a
   * @param {T} b
   * @returns {T}
   * @throws {RangeError} if `a` or `b` is not in the tree
   */
  lca(a, b) {
    const pathA = this.#pathTo(a);
    const pathB = this.#pathTo(b);
    let answer = pathA[0];
    for (let i = 0; i < pathA.length && i < pathB.length && pathA[i] === pathB[i]; i += 1) {
      answer = pathA[i];
    }
    return answer.value;
  }

  /**
   * Root-to-node path of the first preorder occurrence of `value`, found with
   * an iterative preorder that remembers each node's parent.
   * @param {T} value
   * @returns {BinaryTreeNode<T>[]}
   */
  #pathTo(value) {
    /** @type {Map<BinaryTreeNode<T>, BinaryTreeNode<T>|null>} */
    const parent = new Map();
    const stack = this.#root === null ? [] : [this.#root];
    if (this.#root !== null) parent.set(this.#root, null);
    while (stack.length > 0) {
      const node = /** @type {BinaryTreeNode<T>} */ (stack.pop());
      if (node.value === value) {
        // Climb the recorded parents back to the root, then flip the path.
        const path = [];
        /** @type {BinaryTreeNode<T>|null} */
        let step = node;
        while (step !== null) {
          path.push(step);
          step = parent.get(step) ?? null;
        }
        return path.reverse();
      }
      for (const child of [node.right, node.left]) {
        if (child !== null) {
          parent.set(child, node);
          stack.push(child);
        }
      }
    }
    throw new RangeError(`value ${String(value)} is not in the tree`);
  }

  /**
   * Visits every node breadth-first (iterative, safe for any depth).
   * @param {(node: BinaryTreeNode<T>) => void} visit
   */
  #breadthFirst(visit) {
    const queue = this.#root === null ? [] : [this.#root];
    // An index into the array instead of `shift()`, which is O(n) per call.
    for (let head = 0; head < queue.length; head += 1) {
      const node = queue[head];
      visit(node);
      if (node.left !== null) queue.push(node.left);
      if (node.right !== null) queue.push(node.right);
    }
  }

  /**
   * @template U
   * @param {ReadonlyArray<U|null>} values
   * @returns {BinaryTreeNode<U>|null}
   */
  static #build(values) {
    if (!Array.isArray(values)) throw new RangeError('level order must be an array');
    let i = 1;
    /** @type {BinaryTreeNode<U>|null} */
    let root = null;
    if (values.length > 0 && values[0] !== null) {
      root = new BinaryTreeNode(/** @type {U} */ (values[0]));
      /** @type {BinaryTreeNode<U>[]} */
      const waiting = [root]; // FIFO of nodes still to receive their children
      for (let head = 0; head < waiting.length && i < values.length; head += 1) {
        const node = waiting[head];
        for (const side of /** @type {const} */ (['left', 'right'])) {
          const value = i < values.length ? values[i] : null;
          if (value !== null) {
            const child = new BinaryTreeNode(/** @type {U} */ (value));
            node[side] = child;
            waiting.push(child);
          }
          i += 1;
        }
      }
    }
    // Anything left over has no parent: it must be null (also after a null root).
    for (; i < values.length; i += 1) {
      if (values[i] !== null) throw new RangeError(`level-order value ${String(values[i])} at index ${i} has no parent`);
    }
    return root;
  }
}

// --- Runnable demo ------------------------------------------------------------

/**
 * Runnable demo of {@link BinaryTree}: building from a level-order list with `null` holes, the
 * recursive and iterative traversals, level order, height, LCA, mirror and serialisation, the
 * empty tree, and the errors for an orphan value and an unknown LCA node.
 *
 * Run from `dsa/nodejs`: `node datastructures/binarytree/binary-tree.js`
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

  console.log('== Binary tree ==');
  //        1
  //      /   \
  //     2     3
  //    / \     \
  //   4   5     6
  const levels = [1, 2, 3, 4, 5, null, 6];
  const tree = new BinaryTree(levels);
  console.log(`new BinaryTree(${show(levels)}) -> size ${tree.size()}, height ${tree.height()}`);
  run('preorder (root, left, right)', () => tree.preorder());
  run('inorder (left, root, right)', () => tree.inorder());
  run('postorder (left, right, root)', () => tree.postorder());
  // The iterative versions use an explicit stack and must agree with the recursive ones.
  run('postorderIterative() equals postorder()', () => show(tree.postorderIterative()) === show(tree.postorder()));
  run('levelOrder() (one list per level)', () => tree.levelOrder());
  // Lowest common ancestor: the deepest node that has both values below it.
  run('lca(4, 5), lca(4, 6)', () => [tree.lca(4, 5), tree.lca(4, 6)]);
  tree.mirror();
  run('mirror(), then toLevelOrder()', () => tree.toLevelOrder());
  run('edge case: new BinaryTree([]).height()', () => new BinaryTree([]).height());
  // 5 would need a parent, but both children of the null root are already used up.
  run('new BinaryTree([1, null, null, 5]) (orphan value)', () => new BinaryTree([1, null, null, 5]));
  run('lca(4, 99)', () => tree.lca(4, 99));
}

// Run the demo only when this file is the entry point (`node <this file>`); importing the
// module (tests, index.js barrels) must not print anything.
if (process.argv[1] === import.meta.filename) main();
