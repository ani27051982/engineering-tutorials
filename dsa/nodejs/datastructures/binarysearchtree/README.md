# Binary search tree (`BinarySearchTree`)

A binary tree with the **BST property**: for every node, values in the left
subtree are smaller and values in the right subtree are larger. Duplicates are
rejected. The tree is *unbalanced*: its shape depends on insertion order.

File: [`binary-search-tree.js`](binary-search-tree.js)

## When to use it
- Ordered data with fast lookup, min/max and sorted iteration.
- In production prefer a *balanced* tree (red-black, AVL, B-tree) because sorted
  input turns this tree into a linked list. This one exists to teach the basics.

## Complexity (`h` = height: about log2 n when random, n when inserted in sorted order)

| Operation | Time |
|---|---|
| `insert`, `contains`, `remove`, `min`, `max` | O(h) |
| `height`, `inorder`, `preorder` | O(n) |
| `size` | O(1) |
| Space | O(n) |

## API

| Method | Returns | Errors |
|---|---|---|
| `insert(x)` | `true`, or `false` on duplicate | |
| `contains(x)` | boolean | |
| `remove(x)` | `true` if removed | |
| `min()`, `max()` | number | `EmptyCollectionError` when empty |
| `height()` | levels on the longest path (empty = 0) | |
| `size()` | number | |
| `inorder()` | ascending values | |
| `preorder()` | node, left, right (re-inserting it rebuilds the same tree) | |
| `BinarySearchTree.from(iterable)` | new tree | |

## Removal, the interesting part
1. **Leaf**: unlink it.
2. **One child**: the child takes the node's place.
3. **Two children**: copy the **in-order successor** (smallest value in the right
   subtree) into the node, then delete the successor, which has no left child.

## Usage

```js
import { BinarySearchTree } from './binary-search-tree.js';

const t = BinarySearchTree.from([50, 30, 70, 20, 40]);
t.inorder();    // [20, 30, 40, 50, 70]
t.remove(50);   // true; 70 (the successor) becomes the root
t.preorder();   // [70, 30, 20, 40]
```

## Common mistakes
- In the two-children case, copying the successor but forgetting to delete it
  (duplicate value) or dropping the successor's right child.
- Recursive traversals on a degenerate tree overflow the stack. Every method here
  is iterative (explicit stack or level-by-level loop) for that reason.
- Counting height in edges in one place and in nodes in another. Here: nodes, empty = 0.

## How to run
`binary-search-tree.js` ends with a small `main()` demo that prints each step. It runs only
when the file is executed directly; importing it (as the tests and `index.js` do) prints
nothing.

```bash
cd dsa/nodejs
node datastructures/binarysearchtree/binary-search-tree.js
```
