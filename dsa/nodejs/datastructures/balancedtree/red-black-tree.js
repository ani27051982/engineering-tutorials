/**
 * Red-black tree, following CLRS (Introduction to Algorithms, 3rd/4th ed.)
 * RB-INSERT / RB-INSERT-FIXUP and RB-DELETE / RB-DELETE-FIXUP literally.
 *
 * Every node is RED or BLACK, and the tree keeps these invariants:
 * 1. the root is black;
 * 2. a red node has no red child;
 * 3. every path from a node down to a leaf (nil) crosses the same number of
 *    black nodes (the BLACK HEIGHT).
 * Together they force `height <= 2 * log2(n + 1)`: the longest path alternates
 * red and black, the shortest is all black, and both have the same black count.
 *
 * Like the book, the tree uses one shared black SENTINEL `nil` instead of
 * `null` for every missing child and for the root's parent. It is more than a
 * convenience: when a black leaf is deleted, the fix-up starts at `x = nil` and
 * still needs `x.parent` to find x's sibling. `transplant` sets the sentinel's
 * parent for exactly that reason.
 *
 * Insert: plain BST insert of a RED node z, then fix "red parent" violations:
 * - uncle red: recolour parent and uncle black, grandparent red, move z up two levels;
 * - uncle black and z an INNER child (z is the right child of a left parent, or
 *   the mirror): rotate at the parent so z becomes an outer child;
 * - uncle black, z an outer child: parent black, grandparent red, rotate at the
 *   grandparent.
 * Finally colour the root black.
 *
 * Delete: a node with two children is replaced by its in-order SUCCESSOR
 * (minimum of the right subtree), which takes over the deleted node's colour.
 * If the colour that disappeared from the tree was black, the node x that moved
 * into its place carries an "extra black", removed by RB-DELETE-FIXUP's four
 * cases (sibling red; sibling black with two black children; near nephew red &
 * far nephew black; far nephew red) and their mirror images.
 *
 * This is the classic CLRS tree, not a left-leaning red-black tree (LLRB), which
 * produces different shapes.
 *
 * @module datastructures/balancedtree/red-black-tree
 *
 * @author Animesh Kumar Dubey
 */
import { EmptyCollectionError } from '../errors.js';

const RED = 'R';
const BLACK = 'B';

/** One node. Children and parent are never `null`: missing ones are the sentinel. */
class RbNode {
  /**
   * @param {number} value
   * @param {'R'|'B'} color
   * @param {RbNode} nil the tree's sentinel (or `null` while creating the sentinel itself)
   */
  constructor(value, color, nil) {
    /** @type {number} */
    this.value = value;
    /** @type {'R'|'B'} */
    this.color = color;
    /** @type {RbNode} */
    this.left = nil;
    /** @type {RbNode} */
    this.right = nil;
    /** @type {RbNode} */
    this.parent = nil;
  }
}

/**
 * Red-black tree of distinct numbers (CLRS).
 *
 * | operation                       | time      |
 * |---------------------------------|-----------|
 * | insert / remove / contains      | O(log n)  |
 * | min / max / blackHeight         | O(log n)  |
 * | size                            | O(1)      |
 * | height / inorder / preorderColors / validate | O(n) |
 */
export class RedBlackTree {
  /** The shared black sentinel: every leaf, and the root's parent. */
  #nil;
  /** @type {RbNode} */
  #root;
  #size = 0;

  /** Creates an empty tree: the root is the sentinel. */
  constructor() {
    const nil = new RbNode(0, BLACK, /** @type {any} */ (null));
    nil.left = nil;
    nil.right = nil;
    nil.parent = nil;
    this.#nil = nil;
    this.#root = nil;
  }

  /**
   * Builds a tree by inserting the values in order (duplicates skipped). O(n log n).
   * @param {Iterable<number>} values
   * @returns {RedBlackTree}
   */
  static from(values) {
    const tree = new RedBlackTree();
    for (const value of values) tree.insert(value);
    return tree;
  }

  /**
   * Inserts `value` as a red node, then runs the insert fix-up. O(log n).
   * @param {number} value
   * @returns {boolean} false if it was already present
   */
  insert(value) {
    const nil = this.#nil;
    let parent = nil;
    let node = this.#root;
    while (node !== nil) {
      if (value === node.value) return false;
      parent = node;
      node = value < node.value ? node.left : node.right;
    }
    const z = new RbNode(value, RED, nil);
    z.parent = parent;
    if (parent === nil) this.#root = z;
    else if (value < parent.value) parent.left = z;
    else parent.right = z;
    this.#insertFixup(z);
    this.#size += 1;
    return true;
  }

  /**
   * Removes `value` (CLRS RB-DELETE with the in-order successor). O(log n).
   * @param {number} value
   * @returns {boolean} true if it was present
   */
  remove(value) {
    const nil = this.#nil;
    const z = this.#find(value);
    if (z === nil) return false;
    let y = z; // the node that actually leaves its position
    let removedColor = y.color;
    let x; // the node that moves into y's old position (may be the sentinel)
    if (z.left === nil) {
      x = z.right;
      this.#transplant(z, z.right);
    } else if (z.right === nil) {
      x = z.left;
      this.#transplant(z, z.left);
    } else {
      y = this.#minimum(z.right); // in-order successor: has no left child
      removedColor = y.color;
      x = y.right;
      if (y.parent === z) {
        x.parent = y; // matters when x is the sentinel
      } else {
        this.#transplant(y, y.right);
        y.right = z.right;
        y.right.parent = y;
      }
      this.#transplant(z, y);
      y.left = z.left;
      y.left.parent = y;
      y.color = z.color; // the successor takes over z's colour
    }
    // Removing a red node changes no black height; removing a black one does.
    if (removedColor === BLACK) this.#deleteFixup(x);
    this.#size -= 1;
    return true;
  }

  /**
   * True if `value` is stored. O(log n).
   * @param {number} value
   * @returns {boolean}
   */
  contains(value) {
    return this.#find(value) !== this.#nil;
  }

  /**
   * Number of stored values. O(1).
   * @returns {number}
   */
  size() {
    return this.#size;
  }

  /**
   * Nodes on the longest root-to-leaf path (sentinel not counted); empty 0.
   * Always `<= 2 * log2(n + 1)`. O(n).
   * @returns {number}
   */
  height() {
    /** @param {RbNode} node @returns {number} */
    const h = (node) => (node === this.#nil ? 0 : 1 + Math.max(h(node.left), h(node.right)));
    return h(this.#root);
  }

  /**
   * Black nodes from the root down to a nil leaf, root included, nil excluded:
   * empty tree 0, single (black) node 1. Any path gives the same count in a
   * valid tree, so we follow the left spine. O(log n).
   * @returns {number}
   */
  blackHeight() {
    let count = 0;
    for (let node = this.#root; node !== this.#nil; node = node.left) {
      if (node.color === BLACK) count += 1;
    }
    return count;
  }

  /**
   * Smallest value. O(log n).
   * @returns {number}
   * @throws {EmptyCollectionError} if the tree is empty
   */
  min() {
    return this.#minimum(this.#requireRoot('min')).value;
  }

  /**
   * Largest value. O(log n).
   * @returns {number}
   * @throws {EmptyCollectionError} if the tree is empty
   */
  max() {
    let node = this.#requireRoot('max');
    while (node.right !== this.#nil) node = node.right;
    return node.value;
  }

  /**
   * Values in ascending order. O(n).
   * @returns {number[]}
   */
  inorder() {
    /** @type {number[]} */
    const out = [];
    /** @param {RbNode} node */
    const walk = (node) => {
      if (node === this.#nil) return;
      walk(node.left);
      out.push(node.value);
      walk(node.right);
    };
    walk(this.#root);
    return out;
  }

  /**
   * Preorder as `[value, "R" | "B"]` pairs: pins down both shape and colours. O(n).
   * @returns {Array<[number, 'R'|'B']>}
   */
  preorderColors() {
    /** @type {Array<[number, 'R'|'B']>} */
    const out = [];
    /** @param {RbNode} node */
    const walk = (node) => {
      if (node === this.#nil) return;
      out.push([node.value, node.color]);
      walk(node.left);
      walk(node.right);
    };
    walk(this.#root);
    return out;
  }

  /**
   * Checks every invariant from scratch: black root, no red node with a red
   * child, equal black height on every path, strict BST order, consistent
   * parent links and a node count equal to `size()`. O(n).
   * @returns {boolean}
   */
  validate() {
    const nil = this.#nil;
    if (this.#root.color !== BLACK || this.#root.parent !== nil) return false;
    let count = 0;
    /**
     * @param {RbNode} node
     * @param {number} low exclusive
     * @param {number} high exclusive
     * @returns {number} black height of the subtree, or -1 if an invariant fails
     */
    const check = (node, low, high) => {
      if (node === nil) return 0;
      count += 1;
      if (!(node.value > low && node.value < high)) return -1;
      for (const child of [node.left, node.right]) {
        if (child !== nil && child.parent !== node) return -1;
        if (node.color === RED && child.color === RED) return -1;
      }
      const left = check(node.left, low, node.value);
      const right = check(node.right, node.value, high);
      if (left < 0 || right < 0 || left !== right) return -1;
      return left + (node.color === BLACK ? 1 : 0);
    };
    return check(this.#root, -Infinity, Infinity) >= 0 && count === this.#size;
  }

  /**
   * CLRS RB-INSERT-FIXUP: while z's parent is red, the "no red-red" rule is broken.
   * @param {RbNode} start the freshly inserted red node
   */
  #insertFixup(start) {
    let z = start;
    while (z.parent.color === RED) {
      const parent = z.parent;
      const grandparent = parent.parent; // exists: a red parent is never the root
      if (parent === grandparent.left) {
        const uncle = grandparent.right;
        if (uncle.color === RED) {
          // Case 1: recolour and continue from the grandparent.
          parent.color = BLACK;
          uncle.color = BLACK;
          grandparent.color = RED;
          z = grandparent;
        } else {
          if (z === parent.right) {
            // Case 2: inner child; rotate it to the outside (becomes case 3).
            z = parent;
            this.#rotateLeft(z);
          }
          // Case 3: outer child.
          z.parent.color = BLACK;
          z.parent.parent.color = RED;
          this.#rotateRight(z.parent.parent);
        }
      } else {
        // Mirror image: parent is a right child.
        const uncle = grandparent.left;
        if (uncle.color === RED) {
          parent.color = BLACK;
          uncle.color = BLACK;
          grandparent.color = RED;
          z = grandparent;
        } else {
          if (z === parent.left) {
            z = parent;
            this.#rotateRight(z);
          }
          z.parent.color = BLACK;
          z.parent.parent.color = RED;
          this.#rotateLeft(z.parent.parent);
        }
      }
    }
    // Case 1 can colour the root red; the root must always end black.
    this.#root.color = BLACK;
  }

  /**
   * CLRS RB-DELETE-FIXUP: `x` carries an extra black. Push it up, or get rid of
   * it with rotations and recolouring.
   * @param {RbNode} start
   */
  #deleteFixup(start) {
    let x = start;
    while (x !== this.#root && x.color === BLACK) {
      // x may be the sentinel; its parent was set by transplant / remove.
      if (x === x.parent.left) {
        let w = x.parent.right; // sibling
        if (w.color === RED) {
          // Case 1: red sibling; rotate so the sibling becomes black.
          w.color = BLACK;
          x.parent.color = RED;
          this.#rotateLeft(x.parent);
          w = x.parent.right;
        }
        if (w.left.color === BLACK && w.right.color === BLACK) {
          // Case 2: sibling and both nephews black; move the extra black up.
          w.color = RED;
          x = x.parent;
        } else {
          if (w.right.color === BLACK) {
            // Case 3: near nephew red, far nephew black; make the far one red.
            w.left.color = BLACK;
            w.color = RED;
            this.#rotateRight(w);
            w = x.parent.right;
          }
          // Case 4: far nephew red; one rotation finishes the job.
          w.color = x.parent.color;
          x.parent.color = BLACK;
          w.right.color = BLACK;
          this.#rotateLeft(x.parent);
          x = this.#root;
        }
      } else {
        // Mirror image: x is a right child.
        let w = x.parent.left;
        if (w.color === RED) {
          w.color = BLACK;
          x.parent.color = RED;
          this.#rotateRight(x.parent);
          w = x.parent.left;
        }
        if (w.right.color === BLACK && w.left.color === BLACK) {
          w.color = RED;
          x = x.parent;
        } else {
          if (w.left.color === BLACK) {
            w.right.color = BLACK;
            w.color = RED;
            this.#rotateLeft(w);
            w = x.parent.left;
          }
          w.color = x.parent.color;
          x.parent.color = BLACK;
          w.left.color = BLACK;
          this.#rotateRight(x.parent);
          x = this.#root;
        }
      }
    }
    x.color = BLACK;
  }

  /**
   * CLRS LEFT-ROTATE: x's right child y takes x's place, x becomes y's left child.
   * @param {RbNode} x
   */
  #rotateLeft(x) {
    const nil = this.#nil;
    const y = x.right;
    x.right = y.left;
    if (y.left !== nil) y.left.parent = x;
    y.parent = x.parent;
    if (x.parent === nil) this.#root = y;
    else if (x === x.parent.left) x.parent.left = y;
    else x.parent.right = y;
    y.left = x;
    x.parent = y;
  }

  /**
   * CLRS RIGHT-ROTATE: mirror image of {@link RedBlackTree.#rotateLeft}.
   * @param {RbNode} x
   */
  #rotateRight(x) {
    const nil = this.#nil;
    const y = x.left;
    x.left = y.right;
    if (y.right !== nil) y.right.parent = x;
    y.parent = x.parent;
    if (x.parent === nil) this.#root = y;
    else if (x === x.parent.right) x.parent.right = y;
    else x.parent.left = y;
    y.right = x;
    x.parent = y;
  }

  /**
   * CLRS RB-TRANSPLANT: puts subtree `v` where `u` was. Sets `v.parent` even when
   * `v` is the sentinel, because the delete fix-up reads it.
   * @param {RbNode} u
   * @param {RbNode} v
   */
  #transplant(u, v) {
    if (u.parent === this.#nil) this.#root = v;
    else if (u === u.parent.left) u.parent.left = v;
    else u.parent.right = v;
    v.parent = u.parent;
  }

  /**
   * @param {RbNode} start a real node
   * @returns {RbNode} leftmost node of its subtree
   */
  #minimum(start) {
    let node = start;
    while (node.left !== this.#nil) node = node.left;
    return node;
  }

  /**
   * @param {number} value
   * @returns {RbNode} the node holding `value`, or the sentinel
   */
  #find(value) {
    let node = this.#root;
    while (node !== this.#nil && node.value !== value) {
      node = value < node.value ? node.left : node.right;
    }
    return node;
  }

  /**
   * @param {string} operation
   * @returns {RbNode}
   */
  #requireRoot(operation) {
    if (this.#root === this.#nil) throw new EmptyCollectionError(`${operation} on an empty tree`);
    return this.#root;
  }
}
