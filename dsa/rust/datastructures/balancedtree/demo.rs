//! # Balanced trees demo
//!
//! A runnable tour of the two self-balancing trees in this lesson:
//! [`AvlTree`] (heights of siblings differ by at most one) and
//! [`RedBlackTree`] (colour rules keep every root-to-leaf path within a
//! factor of two). Both are fed sorted input, the case that ruins a plain
//! binary search tree, then remove values and check their invariants; `min`
//! of an empty tree shows the error path.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example balancedtree
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::balancedtree::avl::AvlTree;
use dsa::datastructures::balancedtree::redblack::RedBlackTree;

/// Exercises the AVL tree, then the red-black tree.
fn main() {
    println!("== AVL tree ==");
    // Sorted input: a plain BST would reach height 7; rotations keep it at 3.
    let mut avl: AvlTree<i32> = (1..=7).collect();
    println!(
        "collect 1..=7 (sorted) -> height {}, preorder {:?}",
        avl.height(),
        avl.preorder()
    );
    println!(
        "insert(8) -> {}, insert(8) again -> {}",
        avl.insert(8),
        avl.insert(8)
    );
    println!(
        "contains(5) -> {}, min {:?}, max {:?}",
        avl.contains(&5),
        avl.min(),
        avl.max()
    );
    println!(
        "remove(4) (the root) -> {}, preorder {:?}",
        avl.remove(&4),
        avl.preorder()
    );
    println!("validate (BST order + AVL balance) -> {}", avl.validate());
    println!("inorder -> {:?}", avl.inorder());

    println!();
    println!("== Red-black tree ==");
    let mut rb: RedBlackTree<i32> = (1..=5).collect();
    let coloured: Vec<String> = rb
        .preorder_colors()
        .iter()
        .map(|(v, c)| format!("{v}{}", c.letter()))
        .collect();
    println!("collect 1..=5 -> preorder with colours {coloured:?}");
    // Every root-to-leaf path crosses the same number of black nodes.
    println!("height {}, black_height {}", rb.height(), rb.black_height());
    println!("remove(2) -> {}, inorder {:?}", rb.remove(&2), rb.inorder());
    println!("validate (red-black rules) -> {}", rb.validate());
    println!("remove(42) (absent) -> {}", rb.remove(&42));

    // Error path: an empty tree has no minimum.
    let empty: RedBlackTree<i32> = RedBlackTree::new();
    match empty.min() {
        Ok(v) => println!("min of empty -> {v}"),
        Err(e) => println!("min of empty -> error: {e}"),
    }
    let empty_avl: AvlTree<i32> = AvlTree::new();
    match empty_avl.max() {
        Ok(v) => println!("max of empty AVL -> {v}"),
        Err(e) => println!("max of empty AVL -> error: {e}"),
    }
}
