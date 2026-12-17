//! Named regressions for the plain binary tree.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::binarytree::BinaryTree;

#[test]
fn binary_tree_null_nodes_do_not_take_children() {
    // Bug: giving the null left child of 1 a slot puts 3 under it (and
    // drops it), instead of under 2.
    let tree = BinaryTree::from_level_order(&[Some(1), None, Some(2), Some(3)]).unwrap();
    assert_eq!(tree.level_order(), vec![vec![1], vec![2], vec![3]]);
    assert_eq!(tree.inorder(), vec![1, 3, 2]);
}

#[test]
fn postorder_iterative_visits_right_subtree_before_parent() {
    // Bug: emitting a node as soon as its left side is done gives
    // [4, 2, 5, 1, 3]-style output with the parent before its right child.
    let tree =
        BinaryTree::from_level_order(&[Some(1), Some(2), Some(3), Some(4), Some(5)]).unwrap();
    assert_eq!(tree.postorder_iterative(), vec![4, 5, 2, 3, 1]);
    assert_eq!(tree.postorder_iterative(), tree.postorder());
}

#[test]
fn lca_missing_value_is_error_not_the_other_node() {
    // Bug: the one-pass recursive LCA returns the node it found when the
    // other value is absent.
    let tree =
        BinaryTree::from_level_order(&[Some(3), Some(5), Some(1), Some(6), Some(2)]).unwrap();
    assert_eq!(tree.lca(&5, &99), None);
    assert_eq!(tree.lca(&99, &5), None);
    assert_eq!(tree.lca(&6, &2), Some(&5));
}
