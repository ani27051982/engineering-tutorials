//! Two pointers + sorting + BST: removing duplicates from a sorted list
//! gives exactly what a BST (which rejects duplicates) holds in order.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::sorting::mergesort::merge_sort;
use dsa::algorithms::sorting::quicksort::quick_sort;
use dsa::algorithms::twopointers::removeduplicates::remove_duplicates;
use dsa::datastructures::binarysearchtree::BinarySearchTree;

#[test]
fn remove_duplicates_of_sorted_equals_bst_inorder() {
    let mut rng = SplitMix64::new(8);
    for _ in 0..60 {
        let len = rng.index(100);
        let values = rng.vec(len, -25, 25);
        let tree: BinarySearchTree<i64> = values.iter().copied().collect();
        assert_eq!(remove_duplicates(&merge_sort(&values)), tree.inorder());
        assert_eq!(remove_duplicates(&quick_sort(&values)), tree.inorder());
    }
}
