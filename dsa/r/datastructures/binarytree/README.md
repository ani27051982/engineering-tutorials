# Binary tree (R)

File: [`binary_tree.R`](binary_tree.R) · class `BinaryTree` (R6)

## Concept
A **binary tree** is a set of nodes where each node has at most two
children, *left* and *right*. Unlike the [binary search tree](../binarysearchtree/README.md)
it is **not ordered**: any value can sit anywhere, so the interesting
operations are the ways to *walk* it. Nodes are environments (`value`,
`left`, `right`), the same `new_tree_node()` as the BST lesson.

The tree is built from a **level-order list with nulls**, the format
LeetCode uses: `list(1, NULL, 2, 3)` (or `c(1, NA, 2, 3)`) means

```
  1
   \
    2
   /
  3
```

## How it works
**Construction.** Entry 1 is the root (an empty list or a `NULL` root gives
the empty tree). Then the created nodes are taken in FIFO order (a `Queue`),
and each takes the next two entries as its left and right child (`NULL` = no
child). A `NULL` never gets children, which is why 3 above goes under 2.
Missing trailing entries count as `NULL`. Entries left over once no node is
waiting for children must all be `NULL`; a value there would have no parent,
so `list(1, NULL, NULL, 5)` is an error. `to_level_order()` is the inverse:
breadth-first, a value per node and a `NULL` per missing child, trailing
`NULL`s dropped.

**Depth-first traversals** visit the node before (pre-order), between
(in-order) or after (post-order) its two subtrees:

| Order | Rule | For the tree `1(2(4, 5), 3)` |
|---|---|---|
| pre-order | node, left, right | 1 2 4 5 3 |
| in-order | left, node, right | 4 2 5 1 3 |
| post-order | left, right, node | 4 5 2 3 1 |

Each comes twice: **recursive** (`preorder()`, three lines, the R call stack
is the stack) and **iterative** (`preorder_iterative()`, with an explicit
tutorial `Stack`):
* pre-order: pop a node, emit it, push the right child, then the left.
* in-order: go left as far as possible pushing the path; pop, emit, turn right.
* post-order: like in-order, but a node is emitted only once its right
  subtree is finished (its right child was the last node emitted, or it has none).

**Level order** walks breadth-first with a `Queue`, one level at a time.
**Mirror** swaps the children of every node. **Height** counts the levels.
**LCA** (lowest common ancestor) of `a` and `b`: find the root-to-node path
of each (first occurrence in pre-order) and return the last node the two
paths share. A node is its own ancestor (`lca(x, x) = x`); a value that is not
in the tree is an error.

## Complexity
| Operation | Time | Extra space |
|---|---|---|
| construction, `to_level_order` | O(n) | O(w) queue |
| `preorder`, `inorder`, `postorder` (recursive) | O(n) | O(h) R call frames |
| `*_iterative` | O(n) | O(h) stack |
| `level_order`, `height`, `size` | O(n) | O(w) |
| `mirror`, `lca` | O(n) | O(h) |

h = height (log2 n when balanced, n for a chain), w = widest level.

## When to use / when not
* Expression trees, syntax trees, decision trees, file-system-like
  hierarchies, Huffman codes: anything whose shape *is* the information.
* For fast lookup by value use a [BST](../binarysearchtree/README.md) or a
  [balanced tree](../balancedtree/README.md) instead.

## API
| Method | Returns |
|---|---|
| `BinaryTree$new(level_order)` | tree; `tutorial_value_error` for a value without a parent |
| `size()`, `height()` | integers (empty tree 0, one node height 1) |
| `preorder()`, `inorder()`, `postorder()` and the `*_iterative()` twins | numeric vectors |
| `level_order()` | list of numeric vectors, one per level |
| `mirror()` | `NULL`; swaps children everywhere, in place |
| `to_level_order()` | list of numbers and `NULL`s |
| `lca(a, b)` | the ancestor's value; `tutorial_value_error` if a value is missing |

## Usage
```r
source("load_all.R")
t <- BinaryTree$new(list(1, 2, 3, NULL, 4))
t$preorder()            # 1 2 4 3
t$postorder_iterative() # 4 2 3 1
t$level_order()         # list(1, c(2, 3), 4)
t$lca(4, 3)             # 1
t$mirror()
t$to_level_order()      # list(1, 3, 2, NULL, NULL, 4)
```

## R note
R's C stack overflows after roughly a thousand nested calls, so the
recursive traversals fail on a chain a few thousand nodes deep; the
iterative ones (and every other method) don't. The unit tests walk a
2,000-node chain iteratively.

## Common mistakes
* Building with array-heap indexing (children of entry i at 2i+1, 2i+2): then
  `NULL` entries "take" children and `list(1, NULL, 2, 3)` puts 3 in the wrong place.
* Iterative post-order emitting a node before its right subtree.
* Pushing the left child first in iterative pre-order (the right subtree comes out first).
* An LCA that returns the one node it found when the other value is missing.

## How to run
[`binary_tree.R`](binary_tree.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/binarytree/binary_tree.R
```

## Related lessons
* [Binary search tree](../binarysearchtree/README.md), [balanced trees](../balancedtree/README.md).
* [Stack](../stack/README.md) and [queue](../queue/README.md) drive the iterative walks;
  [DFS](../../algorithms/graphtraversal/dfs/README.md) and
  [BFS](../../algorithms/graphtraversal/bfs/README.md) are the same ideas on graphs.
