//! Balanced trees + BST: AVL and red-black trees store the same set as the
//! unbalanced BST, so after the same random inserts and removes all three
//! in-order walks must be equal, while the balanced ones stay within their
//! height bounds (the BST is allowed to degenerate).
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::datastructures::balancedtree::avl::AvlTree;
use dsa::datastructures::balancedtree::redblack::RedBlackTree;
use dsa::datastructures::binarysearchtree::BinarySearchTree;

#[test]
fn avl_and_red_black_inorder_equal_bst_inorder() {
    let mut rng = SplitMix64::new(301);
    for _ in 0..20 {
        let mut bst = BinarySearchTree::new();
        let mut avl = AvlTree::new();
        let mut rb = RedBlackTree::new();
        for _ in 0..300 {
            let value = rng.range(0, 150);
            if rng.index(3) == 0 {
                let removed = bst.remove(&value);
                assert_eq!(avl.remove(&value), removed);
                assert_eq!(rb.remove(&value), removed);
            } else {
                let added = bst.insert(value);
                assert_eq!(avl.insert(value), added);
                assert_eq!(rb.insert(value), added);
            }
        }
        assert_eq!(avl.inorder(), bst.inorder());
        assert_eq!(rb.inorder(), bst.inorder());
        assert_eq!((avl.len(), rb.len()), (bst.len(), bst.len()));
        assert!(avl.validate() && rb.validate());
        assert_eq!(avl.min().ok(), bst.min().ok());
        assert_eq!(rb.max().ok(), bst.max().ok());
    }
}

#[test]
fn sorted_input_degenerates_the_bst_but_not_the_balanced_trees() {
    let n = 1000;
    let bst: BinarySearchTree<i64> = (0..n).collect();
    let avl: AvlTree<i64> = (0..n).collect();
    let rb: RedBlackTree<i64> = (0..n).collect();
    assert_eq!(bst.height(), n as usize);
    let log = ((n + 2) as f64).log2();
    assert!((avl.height() as f64) < 1.4405 * log - 0.3277);
    assert!((rb.height() as f64) <= 2.0 * ((n + 1) as f64).log2());
    assert_eq!(avl.inorder(), bst.inorder());
    assert_eq!(rb.inorder(), bst.inorder());
}
