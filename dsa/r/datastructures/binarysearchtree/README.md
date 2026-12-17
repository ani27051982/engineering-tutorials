# Binary search tree (R)

File: [`binary_search_tree.R`](binary_search_tree.R) · class `BinarySearchTree` (R6)

## Concept
A binary tree where every node's left subtree holds smaller keys and its right
subtree larger keys (duplicates are rejected). Searching follows one path from
the root, so the cost is the tree's height `h`. This tree is **unbalanced**:
random inserts give `h ≈ 1.4·log2(n)`, but sorted inserts give a chain with
`h = n`. Balanced trees (AVL, red-black) fix that at the cost of rotations.

Removing a node with two children copies in its **in-order successor** (the
smallest key in the right subtree) and unlinks the successor node instead,
which has at most one child.

## When to use
* An ordered set with fast insert/lookup and sorted iteration, when input is
  not adversarial. For production, use a balanced tree or a sorted vector with
  binary search.

## Complexity
| Operation | Time |
|---|---|
| `insert`, `contains`, `remove`, `min`, `max` | O(h) |
| `height`, `inorder`, `preorder` | O(n) |
| `size` | O(1) |

## API
| Method | Returns |
|---|---|
| `insert(x)` | `TRUE`, or `FALSE` for a duplicate |
| `contains(x)` | `TRUE`/`FALSE` |
| `remove(x)` | `TRUE` if removed, `FALSE` if absent |
| `min()`, `max()` | key; `tutorial_empty_error` on an empty tree |
| `height()` | nodes on the longest root-to-leaf path; empty tree = 0 |
| `size()` | integer |
| `inorder()`, `preorder()` | numeric vectors |

Keys must be single non-missing numbers (`tutorial_value_error` otherwise).

## Usage
```r
source("load_all.R")
t <- BinarySearchTree$new()
for (x in c(50, 30, 70, 60, 80)) t$insert(x)
t$inorder()    # 30 50 60 70 80
t$remove(50)   # TRUE: 60 (successor) takes the root's place
t$preorder()   # 60 30 70 80
t$height()     # 3
```

## R note: iterative on purpose
The textbook recursive height is

```r
height <- function(node) if (is.null(node)) 0 else 1 + max(height(node$left), height(node$right))
```

It is fine for balanced trees, but R's C stack overflows after roughly a
thousand nested calls, so on a chain-shaped tree built from sorted input it
fails. This lesson walks the tree with the tutorial `Stack` (in-order,
pre-order) and `Queue` (height, level by level). A named regression test
builds a 3,000-deep chain.

## Common mistakes
* Losing the successor's right child when unlinking it.
* Forgetting to update the root when the removed node *is* the root.
* Using `<=` on one side, which lets duplicates in and breaks `contains`.
* Calling `max(height(l), height(r))` on `NULL` children without the `NULL` check.

## How to run
[`binary_search_tree.R`](binary_search_tree.R) ends with a demo that runs this lesson on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/binarysearchtree/binary_search_tree.R
```
