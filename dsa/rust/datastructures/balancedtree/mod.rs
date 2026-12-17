//! # Self-balancing binary search trees: AVL and red-black
//!
//! The [unbalanced BST](crate::datastructures::binarysearchtree) degrades to
//! a linked list on sorted input: height n, every operation O(n). A
//! **balanced** tree restores its shape after every insert and remove with
//! **rotations**, local re-linkings that keep the in-order sequence (so the
//! search-tree order is untouched) while moving one subtree up and another
//! down:
//!
//! ```text
//!        y      rotate right       x
//!       / \     ------------>     / \
//!      x   C                     A   y
//!     / \       <------------       / \
//!    A   B       rotate left       B   C
//! ```
//!
//! Two classic rules for "balanced enough", one file each:
//!
//! * [`avl`]: every node's two subtree heights differ by at most 1. Strict,
//!   so lookups are as fast as it gets: height < 1.4405·log2(n + 2).
//! * [`redblack`]: nodes are coloured so that no path is more than twice as
//!   long as another: height ≤ 2·log2(n + 1). Looser, so it rotates less on
//!   updates; it is behind `std::map` in C++, `TreeMap` in Java and the
//!   Linux scheduler. (Rust's `BTreeMap` is a B-tree instead: many keys per
//!   node, kinder to the CPU cache.)
//!
//! Both store distinct values and give O(log n) insert, remove and lookup in
//! the worst case. The shapes are deterministic under the exact rules in
//! each file, so the shared fixtures compare them node by node.
//!
//! Author: Animesh Kumar Dubey

pub mod avl;
pub mod redblack;
