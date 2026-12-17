# Balanced search trees (`AvlTree`, `RedBlackTree`)

A plain BST is O(h) per operation, and sorted input makes h = n. A **balanced**
BST restructures itself with **rotations** after every insert and remove so that
the height stays O(log n) whatever the input order. This lesson builds the two
classic ones.

| File | Class | Balance rule | Height bound |
|---|---|---|---|
| [`avl-tree.js`](avl-tree.js) | `AvlTree` | every node: `|height(left) - height(right)| <= 1` | `< 1.4405 log2(n + 2) - 0.3277` |
| [`red-black-tree.js`](red-black-tree.js) | `RedBlackTree` (CLRS) | colours: black root, no red-red, equal black height | `<= 2 log2(n + 1)` |

## Rotations
A rotation changes the shape locally but keeps the in-order sequence (A x B y C):
```
      y                x
     / \   right      / \
    x   C  ------>   A   y
   / \     <------      / \
  A   B     left       B   C
```

## AVL, step by step
1. Every node stores its height (leaf = 1); `balance = height(left) - height(right)`.
2. Insert/remove recursively like a BST (remove with two children copies the in-order
   **successor**, then removes it from the right subtree).
3. On the way back up, each node recomputes its height. If `balance > 1`: when the left
   child leans right (`balance(left) < 0`, the LR case) rotate it left first; then rotate
   right. Mirror image for `balance < -1` (RL then RR).
4. A child with balance 0 (only after a remove) gets a SINGLE rotation.
5. After a rotation, update the heights bottom-up: the node that moved down first.

## Red-black (CLRS), step by step
Invariants: (1) root black, (2) no red node has a red child, (3) every root-to-nil path
has the same number of black nodes. A shared black **sentinel** `nil` replaces `null`.
- **Insert**: BST insert a RED node z. While z's parent is red:
  uncle red → recolour parent and uncle black, grandparent red, continue from the grandparent;
  uncle black and z an inner child → rotate at the parent (z becomes an outer child);
  uncle black, z outer → parent black, grandparent red, rotate at the grandparent.
  Finally colour the root black.
- **Delete**: a node with two children is replaced by its successor, which takes over its
  colour. If a BLACK colour left the tree, the node x that moved up carries an "extra black",
  removed by four cases (sibling red; sibling black with black children; near nephew red;
  far nephew red) and their mirrors. x may be the sentinel: its parent pointer is what lets
  the fix-up find the sibling.

Left-leaning red-black trees are a different (simpler) design with different shapes; this
lesson follows CLRS exactly.

## Complexity

| Operation | AVL | Red-black |
|---|---|---|
| `insert`, `remove`, `contains` | O(log n) | O(log n) |
| rotations per insert | at most 2 | at most 2 |
| rotations per remove | up to O(log n) | at most 3 |
| `min`, `max` | O(log n) | O(log n) |
| `height` | O(1) (stored) | O(n) (computed) |
| `inorder`, `preorder`, `validate` | O(n) | O(n) |
| Space | O(n) | O(n) |

## When to use it
- Ordered data with guaranteed O(log n) operations: sorted iteration, min/max, floor/ceiling.
- AVL is more rigidly balanced (faster lookups); red-black does less work on updates. Most
  standard libraries (Java `TreeMap`, C++ `std::map`, the Linux kernel) use red-black trees.
- Not when you only need key lookup: a hash table is O(1) expected.

## API

| Method | Returns | Errors |
|---|---|---|
| `insert(x)` | `true` if added, `false` if a duplicate | |
| `remove(x)` | `true` if removed | |
| `contains(x)`, `size()`, `height()` | boolean, number, number | |
| `min()`, `max()` | number | `EmptyCollectionError` when empty |
| `inorder()` | ascending values | |
| `AvlTree#preorder()` | values in preorder (pins down the shape) | |
| `RedBlackTree#preorderColors()` | `[[value, 'R' or 'B'], ...]` | |
| `RedBlackTree#blackHeight()` | black nodes root → nil (empty 0) | |
| `validate()` | `true` iff every invariant holds (always, for a correct tree) | |
| `AvlTree.from(xs)`, `RedBlackTree.from(xs)` | tree | |

## Usage

```js
import { AvlTree, RedBlackTree } from './index.js';

const avl = AvlTree.from([1, 2, 3, 4, 5, 6, 7]); // sorted input, still balanced
avl.height();                                   // 3
avl.preorder();                                 // [4, 2, 1, 3, 6, 5, 7]

const rb = RedBlackTree.from([10, 20, 30]);
rb.preorderColors();                            // [[20, 'B'], [10, 'R'], [30, 'R']]
rb.remove(20);
rb.validate();                                  // true
```

## Common mistakes
- Updating heights top-down after a rotation (the parent reads the child's stale height).
- Using a double rotation when the child's balance is 0 after a delete.
- Red-black delete with `null` leaves: when x is a missing child, x.parent is unknown and
  the fix-up cannot find the sibling. Use the sentinel (or track the parent separately).
- Forgetting to colour the root black at the end of the insert fix-up.
- Recursion in a red-black/AVL tree is fine (depth O(log n)); in a plain BST it is not.

## How to run
`avl-tree.js` ends with a small `main()` demo that prints each step. It runs only when the
file is executed directly; importing it (as the tests and `index.js` do) prints nothing. The
same demo also exercises `RedBlackTree`.

```bash
cd dsa/nodejs
node datastructures/balancedtree/avl-tree.js
```

## Related lessons
- [`../binarysearchtree`](../binarysearchtree/README.md): the unbalanced starting point.
- [`../binarytree`](../binarytree/README.md): traversals.
- Integration test: `tests/integration/datastructures-balancedtree-bst-inorder.test.js`.
- Regression bugs: `tests/regression/datastructures-balancedtree-bugs.test.js`.
