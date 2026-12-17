# Binary tree (`BinaryTree`)

A **binary tree** is a set of nodes where each node has a value and at most two
children, `left` and `right`. Unlike a binary *search* tree there is no
ordering rule: values can sit anywhere. This lesson is about the shape itself:
building it, walking it in every standard order, measuring it, mirroring it and
finding lowest common ancestors.

File: [`binary-tree.js`](binary-tree.js)

## Building from a level-order list

Trees are written the LeetCode way, level by level with `null` for a missing child:

```
[1, 2, 3, null, 4]          1
                           / \
                          2   3
                           \
                            4
```

Step by step:
1. Entry 0 is the root (`[]` or a `null` root is the empty tree).
2. Keep a FIFO queue of created nodes. Each node in turn consumes the next TWO
   entries as its left and right child (`null` = no child) and enqueues the children it got.
3. A `null` never gets children: in `[1, null, 2, 3]` the 3 is the left child of 2.
4. Missing trailing entries count as `null`.
5. Entries left over when no node is waiting must all be `null`, otherwise the list is
   rejected (`[1, null, null, 5]`: nobody can be 5's parent).

`toLevelOrder()` does the inverse (BFS, `null` for each missing child, trailing `null`s dropped).

## Traversals

| Order | Visit | Example above |
|---|---|---|
| preorder | node, left, right | 1 2 4 3 |
| inorder | left, node, right | 2 4 1 3 |
| postorder | left, right, node | 4 2 3 1 |
| level order | level by level | [[1], [2, 3], [4]] |

Each depth-first order exists twice: **recursive** (the definition, three lines)
and **iterative** with an explicit stack. The iterative versions matter in
JavaScript: a degenerate tree 50,000 levels deep overflows the call stack
recursively but not iteratively.
- *Preorder*: pop a node, emit it, push right then left (so left is popped first).
- *Inorder*: slide down the left spine pushing nodes; pop one, emit, go right.
- *Postorder* (one stack): slide down the left spine; peek at the top; if it has a right
  child you have not just returned from, go there; otherwise emit it and remember it.

**Lowest common ancestor** `lca(a, b)`: the deepest node with both values in its
subtree (a node is its own ancestor). We record the root-to-node path of each
value (first preorder occurrence) and take the last node the two paths share. A
value that is not in the tree is an error.

## Complexity (`n` nodes, `h` height, `w` max width)

| Operation | Time | Extra space |
|---|---|---|
| constructor, `toLevelOrder`, `levelOrder` | O(n) | O(w) |
| `size`, `height`, `mirror` | O(n) | O(w) |
| pre/in/postorder (recursive or iterative) | O(n) | O(h) |
| `lca` | O(n) | O(n) |

## When to use it
- Expression trees, syntax trees, decision trees, Huffman trees: anything hierarchical with two branches.
- To practise tree recursion before BSTs, heaps and balanced trees.
- Not for fast lookup by value (O(n) here): use a BST/balanced tree or a hash table.

## API

| Method | Returns | Errors |
|---|---|---|
| `new BinaryTree(levelOrder?)` | tree | `RangeError` if a value has no parent |
| `size()`, `height()` | number (empty height 0, single node 1) | |
| `preorder()`, `inorder()`, `postorder()` | values (recursive) | |
| `preorderIterative()`, `inorderIterative()`, `postorderIterative()` | same values, explicit stack | |
| `levelOrder()` | `[[root], [level 1...], ...]` | |
| `mirror()` | `undefined` (in place) | |
| `toLevelOrder()` | level-order list with `null`s | |
| `lca(a, b)` | value of the lowest common ancestor | `RangeError` if `a` or `b` is absent |

## Usage

```js
import { BinaryTree } from './index.js';

const tree = new BinaryTree([1, 2, 3, 4, 5, null, 6]);
tree.inorder();            // [4, 2, 5, 1, 3, 6]
tree.postorderIterative(); // [4, 5, 2, 6, 3, 1]
tree.levelOrder();         // [[1], [2, 3], [4, 5, 6]]
tree.lca(4, 5);            // 2
tree.mirror();
tree.toLevelOrder();       // [1, 3, 2, 6, null, 5, 4]
```

## Common mistakes
- Letting `null` entries take children while building: every later child shifts to the wrong parent.
- Iterative postorder that emits a node before its right subtree.
- The popular one-pass recursive LCA returns the node it found even when the other value is missing.
- Height conventions: here a single node has height 1 (nodes, not edges), as in the BST lesson.
- Using `Array#shift()` as the BFS queue: O(n) per call; keep a head index instead.

## How to run
`binary-tree.js` ends with a small `main()` demo that prints each step. It runs only when
the file is executed directly; importing it (as the tests and `index.js` do) prints nothing.

```bash
cd dsa/nodejs
node datastructures/binarytree/binary-tree.js
```

## Related lessons
- [`../binarysearchtree`](../binarysearchtree/README.md): adds the ordering rule.
- [`../balancedtree`](../balancedtree/README.md): BSTs that stay shallow.
- [`../heap`](../heap/README.md): a complete binary tree stored in an array.
- Regression bugs: `tests/regression/datastructures-binarytree-bugs.test.js`.
