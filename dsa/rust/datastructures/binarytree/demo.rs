//! # Binary tree demo
//!
//! A runnable tour of [`BinaryTree`]: building from a level-order list with
//! gaps, the recursive and iterative traversals, level order, height,
//! lowest common ancestor, mirroring, and a level-order list with a child
//! under a missing parent, which is rejected with an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example binarytree
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::binarytree::BinaryTree;

/// Builds the tree below and prints one line per operation.
///
/// ```text
///         1
///        / \
///       2   3
///      / \   \
///     4   5   6
/// ```
fn main() {
    println!("== Binary tree ==");
    // `None` marks a missing child; the list is read level by level.
    let shape = [Some(1), Some(2), Some(3), Some(4), Some(5), None, Some(6)];
    let mut tree = BinaryTree::from_level_order(&shape).expect("every child has a parent");
    println!("from_level_order {shape:?}");
    println!("len -> {}, height -> {}", tree.len(), tree.height());
    println!("preorder -> {:?}", tree.preorder());
    println!("inorder -> {:?}", tree.inorder());
    println!("postorder -> {:?}", tree.postorder());
    // The iterative versions use an explicit stack and must agree.
    println!("preorder_iterative -> {:?}", tree.preorder_iterative());
    println!("inorder_iterative -> {:?}", tree.inorder_iterative());
    println!("postorder_iterative -> {:?}", tree.postorder_iterative());
    println!("level_order -> {:?}", tree.level_order());
    println!("lca(4, 5) -> {:?}", tree.lca(&4, &5));
    println!("lca(4, 6) -> {:?}", tree.lca(&4, &6));
    println!(
        "lca(4, 99) -> {:?} (99 is not in the tree)",
        tree.lca(&4, &99)
    );
    tree.mirror();
    println!("mirror -> level_order {:?}", tree.level_order());
    println!("to_level_order -> {:?}", tree.to_level_order());

    // Edge case: an empty list is an empty tree.
    let empty = BinaryTree::<i32>::from_level_order(&[]).expect("empty is valid");
    println!(
        "from_level_order [] -> len {}, height {}",
        empty.len(),
        empty.height()
    );

    // Gaps are skipped: here 4 becomes the left child of 3, not of the
    // missing left child of 1.
    let gappy =
        BinaryTree::from_level_order(&[Some(1), None, Some(3), Some(4)]).expect("4 has a parent");
    println!(
        "from_level_order [1, None, 3, 4] -> level_order {:?}",
        gappy.level_order()
    );

    // Error path: both children of 1 are missing, so 5 has no parent at all.
    match BinaryTree::from_level_order(&[Some(1), None, None, Some(5)]) {
        Ok(t) => println!("from_level_order [1, None, None, 5] -> {:?}", t.preorder()),
        Err(e) => println!("from_level_order [1, None, None, 5] -> error: {e}"),
    }
}
