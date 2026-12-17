# Binary tree and its traversals (Rust)

`BinaryTree<T>` in [`mod.rs`](mod.rs): a plain binary tree (no ordering rule), built from a
LeetCode-style level-order list, with every classic traversal written both recursively and
iteratively.

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `binarytree`.

```bash
cd dsa/rust
cargo run --example binarytree    # or: make run EXAMPLE=binarytree
```

## What it is

Every node has at most two children, `left` and `right`. Unlike the
[binary search tree](../binarysearchtree/README.md) the values follow no order, so this lesson is
about the **shape** and the ways to **walk** it. Expression trees, syntax trees, decision trees,
Huffman trees and heaps are all binary trees.

## How it works

**Building from a level-order list.** `[1, None, 2, 3]` means: 1 is the root; it has no left child
and a right child 2; 2's left child is 3.

1. Entry 0 is the root (`None` or an empty list gives the empty tree).
2. Keep a FIFO queue of the nodes created so far. Each node, in turn, takes the next two entries
   as its left and right child; a `None` entry means "no child".
3. A `None` is not a node, so it never takes entries. That is why 3 above is the child of 2, not
   of the missing left child of 1.
4. Missing entries at the end count as `None`. A value left over once no node is waiting for
   children has no parent: `from_level_order` returns `OrphanValueError { index }`.

`to_level_order` is the inverse: the same walk, with trailing `None`s trimmed, so a round trip
returns the canonical list.

**Depth-first traversals** visit a node and its two subtrees:

| Order | Visit | Typical use |
|---|---|---|
| preorder | node, left, right | copying or serialising a tree |
| inorder | left, node, right | sorted output of a BST |
| postorder | left, right, node | freeing a tree, evaluating an expression tree |

The iterative versions make the call stack explicit:

* preorder: pop a node, output it, push right then left (so left is popped first);
* inorder: walk left pushing every node; pop one, output it, go to its right child;
* postorder (one stack): walk left pushing; peek the top; if it has a right child that was not the
  node output last, go right; otherwise output and pop it. "Output last" is compared by **node
  identity** (`std::ptr::eq`), not by value, so duplicate values do not confuse it.

**Breadth-first (level order)** uses a queue and returns one `Vec` per level.

**Lowest common ancestor** `lca(a, b)`: record the root-to-node path of each value and return the
last node the two paths share. A node is its own ancestor. If either value is missing the answer
is `None` (the fixtures call it an error).

## Complexity

| Operation | Time | Extra space |
|---|---|---|
| `from_level_order`, `to_level_order`, `level_order` | O(n) | O(w), w = widest level |
| traversals, `len`, `height`, `mirror`, `lca` | O(n) | O(h), h = height |

`height` counts nodes on the longest root-to-leaf path: empty 0, one node 1. Recursive walks use
one stack frame per level, so a very deep chain can overflow the call stack; the iterative
traversals and `Drop` use heap-allocated stacks instead.

## When to use it

As the base for anything tree-shaped. When you need fast search, add an ordering rule (a
[BST](../binarysearchtree/README.md)) and keep it balanced ([AVL / red-black](../balancedtree/README.md)).
When the tree is complete, store it in an array instead (a [heap](../heap/README.md)).

## API

| Fixture name | Rust | Returns |
|---|---|---|
| `build(level_order)` | `BinaryTree::from_level_order(&[Option<T>])` | `Result<Self, OrphanValueError>` |
| `to_level_order()` | same | `Vec<Option<T>>` |
| `preorder()`, `inorder()`, `postorder()` | same, plus `*_iterative()` | `Vec<T>` |
| `level_order()` | same | `Vec<Vec<T>>` |
| `size()`, `height()`, `is_empty()` | `len()`, same, same | `usize` / `bool` |
| `mirror()` | same | `()`, in place |
| `lca(a, b)` | `lca(&a, &b)` | `Option<&T>` |

## Usage

```rust
use dsa::datastructures::binarytree::BinaryTree;

let tree = BinaryTree::from_level_order(&[Some(1), None, Some(2), Some(3)])?;
assert_eq!(tree.preorder(), vec![1, 2, 3]);
assert_eq!(tree.inorder(), vec![1, 3, 2]);
assert_eq!(tree.postorder_iterative(), vec![3, 2, 1]);
assert_eq!(tree.level_order(), vec![vec![1], vec![2], vec![3]]);
assert_eq!(tree.lca(&3, &2), Some(&2));
assert_eq!(tree.lca(&3, &9), None);
```

## Common mistakes

* Letting a `None` entry take children while building (`binary_tree_null_nodes_do_not_take_children`).
* Iterative postorder that outputs a parent before its right subtree, or compares "last visited" by
  value instead of by node (`postorder_iterative_visits_right_subtree_before_parent`).
* The popular one-pass LCA recursion returns the node it found when the other value is absent
  (`lca_missing_value_is_error_not_the_other_node`).
* Mixing height conventions (edges vs nodes); this repository counts nodes.
* Recursing over a degenerate tree of a million nodes; use the iterative versions.

## Related lessons

[Binary search tree](../binarysearchtree/README.md), [balanced trees](../balancedtree/README.md),
[heap](../heap/README.md), [stack](../stack/README.md) and [queue](../queue/README.md) (what the
iterative traversals run on), [DFS](../../algorithms/graphtraversal/dfs/README.md) and
[BFS](../../algorithms/graphtraversal/bfs/README.md) (the same two walks on a general graph).
