//! BST + sorting: an in-order walk of a BST is the sorted list of the
//! distinct values inserted into it.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::sorting::mergesort::merge_sort;
use dsa::datastructures::binarysearchtree::BinarySearchTree;
use std::collections::HashSet;

#[test]
fn inorder_equals_merge_sort_of_distinct_values() {
    let mut rng = SplitMix64::new(31);
    for _ in 0..50 {
        let len = rng.index(80);
        let values = rng.vec(len, -50, 50);
        let mut tree = BinarySearchTree::new();
        for &v in &values {
            tree.insert(v);
        }
        let distinct: Vec<i64> = values
            .iter()
            .copied()
            .collect::<HashSet<_>>()
            .into_iter()
            .collect();
        assert_eq!(tree.inorder(), merge_sort(&distinct));
        assert_eq!(tree.len(), distinct.len());
    }
}

#[test]
fn inorder_stays_sorted_while_removing() {
    let mut rng = SplitMix64::new(32);
    let values = rng.vec(200, 0, 120);
    let mut tree: BinarySearchTree<i64> = values.iter().copied().collect();
    let mut expected: Vec<i64> = merge_sort(&values);
    expected.dedup();
    // Remove values in a scrambled order, re-checking the invariant each time.
    for &v in values.iter().rev().step_by(3) {
        let was_present = expected.contains(&v);
        assert_eq!(tree.remove(&v), was_present);
        expected.retain(|&x| x != v);
        assert_eq!(tree.inorder(), expected);
    }
}
