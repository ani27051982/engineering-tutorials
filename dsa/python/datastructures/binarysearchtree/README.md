# Binary search tree (`BinarySearchTree`)

## Concept
A binary tree where every node's left subtree holds smaller keys and its right
subtree holds larger keys. Searching walks one path from the root, discarding
half of the (balanced) tree at each step. This tree is **unbalanced**: its shape
depends on insertion order, and sorted input produces a "linked list" of height n.

Duplicates are rejected (`insert` returns `False`).

Removal has three cases:
1. **leaf**: unlink it;
2. **one child**: replace the node by its child;
3. **two children**: copy the **in-order successor** (smallest key in the right
   subtree) into the node, then remove the successor (which has no left child).

## When to use it
* Ordered data with frequent inserts/deletes and queries like min, max, "next larger".
* Learning step towards balanced trees (AVL, red-black) and B-trees, which fix the
  O(n) worst case. In production Python reach for `bisect` on a list or a library.

## Complexity (h = height: log n if balanced, n in the worst case)
| Operation | Time |
|---|---|
| `insert`, `contains`, `remove`, `min`, `max` | O(h) |
| `inorder`, `preorder`, `height` | O(n) |
| `size` | O(1) |

## API
| Method | Returns | Errors |
|---|---|---|
| `insert(k)` | `True`, or `False` for a duplicate | |
| `contains(k)` | `bool` | |
| `remove(k)` | `True` if removed, `False` if absent | |
| `min()`, `max()` | key | `ValueError` when empty |
| `height()` | nodes on the longest root-to-leaf path (empty = 0) | |
| `size()` | `int` | |
| `inorder()` | keys ascending | |
| `preorder()` | node, left, right | |

## Usage
```python
from datastructures.binarysearchtree import BinarySearchTree

tree = BinarySearchTree()
for k in [50, 30, 70, 20, 40, 60, 80]:
    tree.insert(k)
tree.remove(50)                     # two children: successor 60 moves up
assert tree.preorder()[0] == 60
assert tree.inorder() == [20, 30, 40, 60, 70, 80]
```

## Common mistakes
* Recursive traversals on a degenerate tree: Python's recursion limit (~1000) is hit.
  This implementation uses loops and explicit stacks; a named regression test proves it.
* Using the predecessor in one language and the successor in another: the shared
  fixtures expect the **successor**.
* Forgetting to update the parent's pointer (or the root) after unlinking a node.
* Counting height in edges instead of nodes (here an empty tree is 0, one node is 1).

## How to run
Run the demo in `main()` at the end of `binary_search_tree.py`; it prints each step of the lesson. From the repo root:

```bash
cd dsa/python
python3 -m datastructures.binarysearchtree.binary_search_tree
```
