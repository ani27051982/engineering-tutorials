# Balanced search trees (`AVLTree`, `RedBlackTree`)

## What it is
A [binary search tree](../binarysearchtree/README.md) answers search, insert and
remove in O(height), but sorted input turns it into a linked list of height n.
A **balanced** search tree repairs its shape after every update so the height stays
O(log n). This lesson builds the two classic ones:

* **AVL tree** (`avl_tree.py`): every node's two subtrees differ in height by at most 1.
  Strictly balanced, so lookups are as fast as possible.
* **Red-black tree** (`red_black_tree.py`, CLRS chapter 13): looser colour rules, fewer
  rotations per update. Used by Java's `TreeMap` and C++'s `std::map`.

Both store distinct keys (`insert` of a duplicate returns `False`).

## How it works
**Rotations** are the shared tool: they re-hang three subtrees in O(1) and keep the
in-order sequence intact.

```
      y                 x
     / \    right      / \
    x   c   ----->    a   y
   / \      <-----       / \
  a   b      left       b   c
```

### AVL
Each node stores its height (leaf = 1); `balance = height(left) - height(right)`.
Insert and remove are recursive; on the way back up every node is rebalanced:
1. `balance > 1` (left-heavy): if the left child leans right (`balance < 0`), rotate
   left at the left child first (left-right case); then rotate right.
2. `balance < -1`: the mirror image (right-left case, then rotate left).
3. A child with balance 0 (possible only during remove) gets a **single** rotation.

Remove with two children copies the in-order **successor** (min of the right subtree)
into the node and removes the successor from the right subtree. After a rotation the
lower node's height is updated first, then the new root's.

### Red-black (CLRS)
Rules: the root is black; the nil leaves are black; a red node has no red child; every
path from a node down to a nil leaf has the same number of black nodes. These force
`height <= 2 log2(n + 1)`.

* **Insert** a red node like a BST insert, then fix a red-red violation:
  uncle red: recolour parent and uncle black, grandparent red, continue at the
  grandparent; uncle black and the node is an "inner" child: rotate at the parent;
  then recolour parent black, grandparent red and rotate at the grandparent.
  Finally colour the root black.
* **Remove** as in a BST (two children: the successor takes the node's place and
  colour). If a black node left the tree, the replacement `x` carries an "extra
  black", pushed up or absorbed by the four CLRS cases (sibling red; sibling black
  with two black children; near nephew red; far nephew red) and their mirrors.
* A shared black **sentinel** `nil` stands for every missing child, so the fix-up can
  read `x.parent` even when `x` is "no node".

Left-leaning red-black trees produce different shapes; the shared fixtures compare
exact shapes, so this is the CLRS variant.

## Complexity
| Operation | AVL | Red-black |
|---|---|---|
| `insert`, `remove`, `contains`, `min`, `max` | O(log n) | O(log n) |
| rotations per insert / remove | O(1) / O(log n) | at most 2 / 3 |
| `inorder`, `preorder(_colors)`, `validate` | O(n) | O(n) |
| `height` | O(1) (stored) | O(n) |
| height bound | `< 1.4405 log2(n + 2) - 0.3277` | `<= 2 log2(n + 1)` |

## API
| Method | Returns | Errors |
|---|---|---|
| `insert(x)` | `True` if added, `False` for a duplicate | |
| `remove(x)` | `True` if removed, `False` if absent | |
| `contains(x)`, `size()`, `height()` | | |
| `min()`, `max()` | key | `ValueError` when empty |
| `inorder()` | keys ascending | |
| `preorder()` (AVL) | preorder keys: pins the exact shape | |
| `preorder_colors()` (RB) | `[[key, "R" or "B"], ...]` | |
| `black_height()` (RB) | black nodes root to nil, root included | |
| `validate()` | `True` iff every invariant holds | |

## When to use it
* Ordered maps and sets with guaranteed O(log n): range queries, floor/ceiling,
  ordered iteration, schedulers, interval bookkeeping.
* AVL when lookups dominate (shorter tree); red-black when updates dominate.
* Not when you only need lookups by key (a hash table is O(1)), or for static data
  (sort once and use binary search). Python has no built-in balanced tree; `bisect`
  on a sorted list is the usual substitute for small data.

## Usage
```python
from datastructures.balancedtree import AVLTree, RedBlackTree

avl, rb = AVLTree(), RedBlackTree()
for key in range(1, 8):          # sorted input: a plain BST would have height 7
    avl.insert(key)
    rb.insert(key)
assert avl.preorder() == [4, 2, 1, 3, 6, 5, 7] and avl.height() == 3
assert rb.preorder_colors()[0] == [2, "B"] and rb.black_height() == 2
assert avl.remove(4) and avl.inorder() == [1, 2, 3, 5, 6, 7] and avl.validate()
assert rb.remove(4) and rb.validate()
```

## Common mistakes
* AVL: updating the new root's height before the lowered node's.
* AVL: using a double rotation when the child's balance is 0 (on remove).
* Red-black: forgetting to blacken the root after the insert fix-up.
* Red-black: delete fix-up when `x` is nil: without a sentinel (or an explicit parent
  variable) the sibling cannot be found.
* Using the predecessor on remove: the shared fixtures expect the successor.

## How to run
Run the demo in `main()` at the end of `avl_tree.py`; it prints each step of the lesson, the red-black tree included. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.balancedtree.avl_tree
```

## Related lessons
[binarysearchtree](../binarysearchtree/README.md), [binarytree](../binarytree/README.md),
[heap](../heap/README.md), [hashtable](../hashtable/README.md).
