//! Two pointers + sorting + BST: removing duplicates from a sorted list
//! gives exactly what a BST (which rejects duplicates) holds in order.

use crate::support::SplitMix64;
use dsa::algorithms::sorting::{merge_sort, quick_sort};
use dsa::algorithms::twopointers::{pair_sum, remove_duplicates};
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

#[test]
fn pair_sum_on_sorted_output_finds_a_valid_pair_whenever_one_exists() {
    let mut rng = SplitMix64::new(9);
    for _ in 0..100 {
        let len = rng.index(30);
        let sorted = merge_sort(&rng.vec(len, -20, 20));
        let target = rng.range(-40, 40);
        let exists = (0..sorted.len())
            .any(|i| (i + 1..sorted.len()).any(|j| sorted[i] + sorted[j] == target));
        match pair_sum(&sorted, target) {
            Some((i, j)) => {
                assert!(i < j);
                assert_eq!(sorted[i] + sorted[j], target);
            }
            None => assert!(!exists, "missed a pair for {target} in {sorted:?}"),
        }
    }
}
