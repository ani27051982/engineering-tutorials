# Binary tree (`BinaryTree`)

## What it is
A tree where each node has at most two children, a left and a right one. Unlike
the [binary search tree](../binarysearchtree/README.md), the values follow **no
order**; this lesson is about building trees and **walking** them, the skeleton of
almost every tree algorithm (expression trees, file systems, parse trees, LCA).

## How it works
**Building from a level-order list** (the format LeetCode uses), e.g. `[1, 2, 3, None, 4]`:
1. Entry 0 is the root (an empty list or a `None` root gives an empty tree).
2. Created nodes are taken in FIFO order; each one takes the next two entries as its
   left and right child (`None` = no child).
3. A `None` creates no node, so it takes **no children**: in `[1, None, 2, 3]`, the 3
   is the left child of 2.
4. Missing trailing entries count as `None`; non-`None` entries left over once no node
   is waiting for children are an error (`[1, None, None, 5]`, `[None, 1]`).

```
[1, 2, 3, 4, 5, None, 6, None, None, 7]          1
                                               /   \
                                              2     3
                                             / \     \
                                            4   5     6
                                               /
                                              7
```

**Traversals** of that tree:

| Order | Rule | Result |
|---|---|---|
| preorder | node, left, right | 1 2 4 5 7 3 6 |
| inorder | left, node, right | 4 2 7 5 1 3 6 |
| postorder | left, right, node | 4 7 5 2 6 3 1 |
| level order | level by level, left to right | [[1], [2, 3], [4, 5, 6], [7]] |

Each depth-first order exists twice: **recursive** (mirrors the definition) and
**iterative** with an explicit stack (needed in Python for deep trees, since CPython
stops at about 1000 nested calls):
* preorder: pop a node, emit it, push right then left;
* inorder: push the whole left spine, pop, emit, continue from the right child;
* postorder (one stack): emit a node only once its right subtree is done, i.e. when it
  has no right child or the node emitted last IS its right child.

**`mirror()`** swaps left and right of every node. **`to_level_order()`** is the
inverse of the constructor: a BFS writing each node's value and `None` for every
missing child of an existing node, with trailing `None`s removed.

**`lca(a, b)`** (lowest common ancestor): find the root-to-node path of each value
(first occurrence in preorder) and return the last node the two paths share. A node is
its own ancestor; a value that is not in the tree is a `KeyError`.

## Complexity
| Operation | Time | Extra space |
|---|---|---|
| construction, `size`, `height`, `to_level_order`, `mirror` | O(n) | O(w) or O(h) |
| `preorder`/`inorder`/`postorder` (+ `_iterative`) | O(n) | O(h) |
| `level_order` | O(n) | O(w) |
| `lca` | O(n) | O(n) |

h = height, w = widest level.

## API
| Method | Returns | Errors |
|---|---|---|
| `BinaryTree(level_order)` | tree | `ValueError` for a value without a parent |
| `size()`, `height()` | node count; nodes on the longest root-to-leaf path (empty 0) | |
| `preorder()`, `inorder()`, `postorder()` and `*_iterative()` | value lists | |
| `level_order()` | list of levels | |
| `mirror()` | `None` (in place) | |
| `to_level_order()` | level-order list with `None` holes | |
| `lca(a, b)` | ancestor's value | `KeyError` if `a` or `b` is missing |

## When to use it
* Whenever data is naturally hierarchical, or as the starting point for BSTs, heaps,
  segment trees and tries.
* Not for searching by value: without an order every search is O(n). Use a BST or a hash table.

## Usage
```python
from datastructures.binarytree import BinaryTree

tree = BinaryTree([3, 5, 1, 6, 2, 0, 8])
assert tree.inorder() == tree.inorder_iterative() == [6, 5, 2, 3, 0, 1, 8]
assert tree.level_order() == [[3], [5, 1], [6, 2, 0, 8]]
assert tree.lca(6, 2) == 5 and tree.lca(6, 8) == 3
tree.mirror()
assert tree.to_level_order() == [3, 1, 5, 8, 0, 2, 6]
```

## Common mistakes
* Giving `None` entries children while building (shifts every later node).
* Iterative postorder that emits the parent before its right subtree.
* Iterative preorder pushing left before right (yields node, right, left).
* LCA returning the one node it found when the other value is missing.
* Counting height in edges instead of nodes (here: empty 0, one node 1).

## How to run
Run the demo in `main()` at the end of `binary_tree.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.binarytree.binary_tree
```

## Related lessons
[binarysearchtree](../binarysearchtree/README.md), [balancedtree](../balancedtree/README.md),
[heap](../heap/README.md) (a complete binary tree in an array), [bfs](../../algorithms/graphtraversal/bfs/README.md)
and [dfs](../../algorithms/graphtraversal/dfs/README.md) (the same walks on graphs).
