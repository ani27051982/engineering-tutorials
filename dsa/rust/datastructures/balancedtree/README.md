# Self-balancing search trees: AVL and red-black (Rust)

| Tree | File | Type | Balance rule | Height bound |
|---|---|---|---|---|
| AVL | [`avl.rs`](avl.rs) | `AvlTree<T>` | subtree heights differ by at most 1 | < 1.4405·log2(n + 2) |
| Red-black | [`redblack.rs`](redblack.rs) | `RedBlackTree<T>` | colour rules (below) | ≤ 2·log2(n + 1) |

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `balancedtree`.

```bash
cd dsa/rust
cargo run --example balancedtree    # or: make run EXAMPLE=balancedtree
```

## What it is

A [binary search tree](../binarysearchtree/README.md) that repairs its own shape after every
insert and remove, so it can never degrade into a linked list. Both trees here store **distinct**
values and give O(log n) insert, remove and lookup in the **worst case**.

The repair tool is the **rotation**: a local re-linking that keeps the in-order sequence (so the
search order is untouched) while moving one subtree up and another down.

```text
       y      rotate right       x
      / \     ------------>     / \
     x   C                     A   y
    / \       <------------       / \
   A   B       rotate left       B   C
```

## How it works

### AVL

1. Every node stores its height (a leaf has height 1). Balance = height(left) − height(right).
2. Insert or remove recursively, exactly like a plain BST. Removing a node with two children
   replaces its value with its in-order successor (the minimum of its right subtree) and removes
   that instead.
3. On the way back up, every node on the path recomputes its height. If its balance reaches ±2:

   | balance | child's balance | fix | case |
   |---|---|---|---|
   | +2 | left child ≥ 0 | rotate right | LL |
   | +2 | left child < 0 | rotate left at the left child, then right | LR |
   | −2 | right child ≤ 0 | rotate left | RR |
   | −2 | right child > 0 | rotate right at the right child, then left | RL |

4. After a rotation, recompute heights **bottom-up**: the node that went down first, then the one
   that came up.

### Red-black (CLRS)

Rules: every node is red or black; the root is black; a red node has no red child; every path
from a node down to an empty child passes the same number of black nodes (the black height).

1. Insert as in a BST and colour the new node red. Only "red child of a red parent" can break.
2. Fix up while the parent is red, looking at the uncle: a red uncle means recolour parent and
   uncle black, grandparent red, and continue from the grandparent (case 1); a black uncle means
   one or two rotations plus a recolouring, and the loop ends (cases 2 and 3).
3. Colour the root black at the end.
4. Remove as in CLRS: splice out the node (or its successor), and if a black node was removed, run
   the delete fix-up from the child `x` that took its place, using the sibling's colours (four
   cases each side). `x` can be the empty sentinel, so the sentinel's parent must be set by the
   splice.

The nodes live in a `Vec` arena with index links and slot 0 as the shared black sentinel: CLRS
needs parent links (two owners per node, which `Box` cannot express) and reads the sentinel's
parent during the delete fix-up. Freed slots are reused.

## Complexity

| Operation | AVL | Red-black |
|---|---|---|
| `insert`, `remove`, `contains`, `min`, `max` | O(log n) | O(log n) |
| rotations per insert | ≤ 2 | ≤ 2 |
| rotations per remove | O(log n) | ≤ 3 |
| `len` | O(1) | O(1) |
| `height` | O(1) | O(n) |
| `inorder`, `preorder`/`preorder_colors`, `validate` | O(n) | O(n) |
| space | O(n) | O(n) |

## When to use it

Whenever you need a sorted set or map with guaranteed O(log n) updates: ordered iteration,
floor/ceiling, range queries, schedulers, interval bookkeeping. AVL is more strictly balanced, so
lookups are a little faster; red-black rotates less on updates (it is behind C++ `std::map`, Java
`TreeMap` and the Linux scheduler). In real Rust code use `std::collections::BTreeMap` /
`BTreeSet`, a B-tree with many keys per node that is kinder to the CPU cache. If you never need
order, a [hash table](../hashtable/README.md) is faster on average.

## API

| Fixture name | Rust | Returns |
|---|---|---|
| `insert(x)` / `remove(x)` | `insert(x)` / `remove(&x)` | `bool`: whether the set changed |
| `contains(x)` | `contains(&x)` | `bool` |
| `inorder()` | same | sorted `Vec<T>` |
| `preorder()` (AVL) | same | `Vec<T>`, the exact shape |
| `preorder()` (red-black) | `preorder_colors()` | `Vec<(T, Color)>`; `Color::letter()` gives `"R"`/`"B"` |
| `height()`, `size()`, `is_empty()` | `height()`, `len()`, same | |
| `min()` / `max()` | same | `Result<&T, DsaError>` (`Empty`) |
| `validate()` | same | `bool`: order, balance / colour rules hold |

Red-black also has `black_height()`. Both implement `FromIterator`.

## Usage

```rust
use dsa::datastructures::balancedtree::avl::AvlTree;
use dsa::datastructures::balancedtree::redblack::RedBlackTree;

let avl: AvlTree<i32> = (1..=7).collect(); // sorted input, still balanced
assert_eq!(avl.height(), 3);
assert_eq!(avl.preorder(), vec![4, 2, 1, 3, 6, 5, 7]);

let mut rb: RedBlackTree<i32> = [10, 20, 30].into_iter().collect();
assert!(rb.remove(&20));
assert!(rb.validate());
assert_eq!(rb.inorder(), vec![10, 30]);
```

## Common mistakes

* AVL: using a double rotation when the child's balance is 0 after a removal
  (`avl_remove_with_balanced_child_uses_single_rotation`).
* AVL: updating the upper node's height before the lower one after a rotation
  (`avl_height_updated_after_rotation_bottom_up`).
* Red-black: forgetting to colour the root black after the insert fix-up
  (`rb_root_is_recoloured_black_after_insert_fixup`).
* Red-black: treating an empty child as "no node" in the delete fix-up, when CLRS needs its parent
  (`rb_delete_fixup_handles_nil_x_with_parent`).
* Losing the BST order in a rotation by re-attaching the middle subtree (B above) to the wrong side.

## Related lessons

[Binary search tree](../binarysearchtree/README.md) (the unbalanced version),
[binary tree](../binarytree/README.md) (traversals), [hash table](../hashtable/README.md)
(unordered alternative), [linked list](../linkedlist/README.md) (the same arena-with-indices idea).
