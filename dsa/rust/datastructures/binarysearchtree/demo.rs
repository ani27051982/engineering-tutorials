//! # Binary search tree demo
//!
//! A runnable tour of [`BinarySearchTree`]: inserts (duplicates rejected),
//! the three walks, `contains`, `min`/`max`, the three removal cases (leaf,
//! one child, two children), the degenerate "sorted input" tree, and `min`
//! on an empty tree, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example binarysearchtree
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::binarysearchtree::BinarySearchTree;

/// Builds a small tree and prints one line per operation.
fn main() {
    println!("== Binary search tree ==");
    let mut tree = BinarySearchTree::new();
    for x in [50, 30, 70, 20, 40, 60, 80] {
        tree.insert(x);
    }
    println!(
        "insert 50, 30, 70, 20, 40, 60, 80 -> len {}, height {}",
        tree.len(),
        tree.height()
    );
    println!(
        "insert(40) again -> {} (duplicates are rejected)",
        tree.insert(40)
    );
    // In-order visits left subtree, node, right subtree: always sorted.
    println!("inorder -> {:?}", tree.inorder());
    println!("preorder -> {:?}", tree.preorder());
    println!(
        "contains(60) -> {}, contains(65) -> {}",
        tree.contains(&60),
        tree.contains(&65)
    );
    println!("min -> {:?}, max -> {:?}", tree.min(), tree.max());

    // The three removal cases.
    println!(
        "remove(20) (a leaf) -> {}, preorder {:?}",
        tree.remove(&20),
        tree.preorder()
    );
    println!(
        "remove(30) (one child) -> {}, preorder {:?}",
        tree.remove(&30),
        tree.preorder()
    );
    // Two children: the in-order successor (smallest on the right) takes its place.
    println!(
        "remove(50) (two children) -> {}, preorder {:?}",
        tree.remove(&50),
        tree.preorder()
    );
    println!("remove(99) (absent) -> {}", tree.remove(&99));

    // Edge case: sorted input builds a "tree" that is really a linked list.
    let skewed: BinarySearchTree<i32> = (1..=6).collect();
    println!(
        "collect 1..=6 (sorted input) -> height {} for {} values",
        skewed.height(),
        skewed.len()
    );

    // Error path: min of an empty tree is an error, not a panic.
    let empty: BinarySearchTree<i32> = BinarySearchTree::new();
    match empty.min() {
        Ok(v) => println!("min of empty -> {v}"),
        Err(e) => println!("min of empty -> error: {e}"),
    }
}
