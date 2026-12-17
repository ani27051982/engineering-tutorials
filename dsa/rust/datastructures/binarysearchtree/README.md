# Binary search tree (Rust)

`BinarySearchTree<T: Ord>` in [`mod.rs`](mod.rs): an unbalanced BST of distinct values.

## How to run

Run the lesson's demo from the language folder; it prints each operation and its result. Rust can't
put `main` in a library file such as `mod.rs`, so the demo is [`demo.rs`](demo.rs) next to the
lesson, registered in `Cargo.toml` as the example `binarysearchtree`.

```bash
cd dsa/rust
cargo run --example binarysearchtree    # or: make run EXAMPLE=binarysearchtree
```

## Concept

For every node, values in the left subtree are smaller and values in the right subtree are
larger. A search compares with the node and discards one whole subtree per step. Duplicates are
rejected (`insert` returns `false`).

Removing a node has three cases: a **leaf** is unlinked; a node with **one child** is replaced
by that child; a node with **two children** takes the value of its **in-order successor** (the
smallest value in its right subtree), and the successor's old node, which has no left child, is
unlinked.

### Rust notes

* Children are `Option<Box<Node<T>>>`: each node owns its subtrees.
* Insert and remove walk down with a `&mut Option<Box<Node>>` "cursor": decide the direction with
  a shared borrow first, then take the mutable step. This is the standard way to satisfy the
  borrow checker without `unsafe`.
* An unbalanced tree can be `n` levels deep, so traversals use an explicit `Vec` stack and `Drop`
  is written by hand; recursion (including the compiler-generated recursive drop) overflows the
  stack at around 10,000 sorted inserts. The regression test proves it on a 256 KiB stack.

## When to use it

To learn ordered search trees. For real ordered maps and sets use `BTreeMap`/`BTreeSet`, which
stay balanced. A plain BST is fine when keys arrive in random order.

## Complexity

| Operation | Average (random inserts) | Worst (sorted inserts) |
|---|---|---|
| `insert`, `contains`, `remove`, `min`, `max` | O(log n) | O(n) |
| `height`, `inorder`, `preorder` | O(n) | O(n) |

## API

| Fixture name | Rust | Returns |
|---|---|---|
| `insert(x)` | `insert(x)` | `bool` (`false` on duplicate) |
| `contains(x)` | `contains(&x)` | `bool` |
| `remove(x)` | `remove(&x)` | `bool` |
| `min()` / `max()` | same | `Result<&T, DsaError>` (`Empty`) |
| `height()` | same | `usize` (empty = 0, one node = 1) |
| `size()` | `len()` | `usize` |
| `inorder()` / `preorder()` | same | `Vec<T>` |

## Usage

```rust
use dsa::datastructures::binarysearchtree::BinarySearchTree;

let mut tree: BinarySearchTree<i32> = [50, 30, 70, 20, 40, 60, 80, 65].into_iter().collect();
assert_eq!(tree.height(), 4);
assert!(tree.remove(&50));                    // two children: successor 60 moves up
assert_eq!(tree.preorder(), vec![60, 30, 20, 40, 70, 65, 80]);
assert_eq!(tree.min()?, &20);
```

## Common mistakes

* Using the predecessor in one language and the successor in another: both are valid BSTs but
  the shapes differ, so the shared pre-order fixtures disagree.
* Forgetting to reattach the successor's right child when unlinking it.
* Decrementing the size when `remove` did not find the value.
* Recursion on deep (degenerate) trees: stack overflow, including in `Drop`.
