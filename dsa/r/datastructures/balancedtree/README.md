# Balanced search trees: AVL and red-black (R)

| Variant | File | Class |
|---|---|---|
| AVL tree | [`avl_tree.R`](avl_tree.R) | `AvlTree` |
| Red-black tree (CLRS) | [`red_black_tree.R`](red_black_tree.R) | `RedBlackTree` |
| Shared walks and key check | [`balanced_tree_walks.R`](balanced_tree_walks.R) | functions `ds_balanced_*` |

## Concept
A [binary search tree](../binarysearchtree/README.md) answers lookups in
O(height), but sorted input turns it into a chain of height n. A **balanced**
search tree repairs its shape after every insert and remove with
**rotations**, local re-linkings that keep the in-order sequence (so the BST
property survives) while moving one subtree up and another down:

```
      y                x
     / \   right      / \
    x   C  ------>   A   y
   / \     <------      / \
  A   B     left       B   C
```

* **AVL**: every node stores its subtree height (leaf = 1), and every node
  keeps `|height(left) − height(right)| ≤ 1`. Strictly balanced:
  height < 1.44·log2(n + 2).
* **Red-black**: every node is red or black; the root is black, a red node
  has no red child, and every root-to-leaf path has the same number of black
  nodes (the *black height*). Looser: height ≤ 2·log2(n + 1), but fewer
  rotations per update. This lesson follows CLRS ("Introduction to
  Algorithms") exactly, with a black sentinel `nil` standing for every leaf
  and for the root's parent. (Left-leaning red-black trees build different
  shapes and are not used.)

Both store distinct numbers; duplicates are rejected.

## How it works
**AVL insert/remove** are recursive (safe: the depth is O(log n)). After the
recursive call, every node on the way back up recomputes its height and, if
`|balance| > 1`, is rebalanced with exactly these rules:

| balance(node) | child's balance | case | fix |
|---|---|---|---|
| > 1 | balance(left) ≥ 0 | LL | rotate right at the node |
| > 1 | balance(left) < 0 | LR | rotate left at the left child, then right at the node |
| < −1 | balance(right) ≤ 0 | RR | rotate left at the node |
| < −1 | balance(right) > 0 | RL | rotate right at the right child, then left at the node |

A child with balance 0 happens only after a removal and takes a *single*
rotation. Removing a node with two children copies the in-order successor's
value into it and removes the successor from the right subtree.

**Red-black insert** (RB-INSERT-FIXUP): insert as in a BST and colour the new
node red. While its parent is red:
1. uncle red → colour parent and uncle black, grandparent red, continue from the grandparent;
2. uncle black and the node is an *inner* child → rotate at the parent (becomes case 3);
3. uncle black, outer child → colour parent black, grandparent red, rotate at the grandparent.

Finally colour the root black.

**Red-black delete** (RB-DELETE + RB-DELETE-FIXUP): a node with two children
is replaced by its in-order successor, which takes over its colour. If a
black node left its position, the node `x` that moved up carries an "extra
black", removed by four cases on its sibling `w` (sibling red; sibling black
with two black children; near nephew red; far nephew red) and their mirror
images. `x` can be the sentinel, whose `parent` the transplant has set, so
the sibling is still reachable.

## Complexity
| Operation | AVL | Red-black |
|---|---|---|
| `insert`, `remove`, `contains`, `min`, `max` | O(log n) | O(log n) |
| rotations per insert / remove | ≤ 2 / O(log n) | ≤ 2 / ≤ 3 |
| `size` | O(1) | O(1) |
| `height` | O(1) (stored) | O(n) |
| `black_height` | — | O(log n) |
| `inorder`, `preorder`, `preorder_colors`, `validate` | O(n) | O(n) |

## When to use / when not
* Ordered maps and sets: sorted iteration, min/max, predecessor/successor,
  range scans, with guaranteed O(log n) updates. Red-black trees back
  `std::map` and Java's `TreeMap`; AVL trees suit lookup-heavy workloads
  (they are shorter).
* For exact-match lookups only, a [hash table](../hashtable/README.md) is
  simpler and O(1) expected. For a static set, a sorted vector with binary
  search beats both.

## API
| Method | `AvlTree` | `RedBlackTree` |
|---|---|---|
| `insert(x)`, `remove(x)` | `TRUE`/`FALSE` | same |
| `contains(x)`, `size()`, `height()` | | same |
| `min()`, `max()` | `tutorial_empty_error` when empty | same |
| `inorder()` | ascending keys | same |
| `preorder()` | keys in pre-order (the exact shape) | — |
| `preorder_colors()` | — | `list(list(value, "R"/"B"), ...)` in pre-order |
| `black_height()` | — | black nodes root to leaf (root included) |
| `validate()` | BST order, stored heights, balance, size | colours, black heights, BST order, parent links, size |

## Usage
```r
source("load_all.R")
avl <- AvlTree$new()
for (x in 1:7) avl$insert(x)    # sorted input
avl$preorder()                  # 4 2 1 3 6 5 7: perfectly balanced
rb <- RedBlackTree$new()
for (x in 1:3) rb$insert(x)
rb$preorder_colors()            # list(list(2, "B"), list(1, "R"), list(3, "R"))
rb$validate()                   # TRUE
```

## Common mistakes
* **Updating heights top-down after a rotation**: the node that moved down
  must be recomputed first, the new subtree root second.
* Using a double rotation when the child's balance is 0 (only possible on removal).
* Forgetting to colour the root black after the insert fix-up.
* **Delete fix-up with `x` = nil**: without a sentinel whose `parent` is set,
  the sibling of a removed black leaf cannot be found.
* Mixing up the mirror cases (left/right) in the red-black fix-ups; the
  fixtures exercise every case and its mirror image.

## How to run
[`avl_tree.R`](avl_tree.R) ends with a demo that runs every part of this lesson (all the files above) on a small example and prints each step, including an edge case and a caught error; run it from the language folder:

```bash
cd dsa/r
Rscript datastructures/balancedtree/avl_tree.R
```

## Related lessons
* [Binary search tree](../binarysearchtree/README.md): the unbalanced version;
  an integration test checks that all three give the same in-order.
* [Heap](../heap/README.md): partially ordered, cheaper when you only need the minimum.
