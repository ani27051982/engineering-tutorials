//! Named regressions for the AVL and red-black trees.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::balancedtree::avl::AvlTree;
use dsa::datastructures::balancedtree::redblack::{Color, RedBlackTree};

#[test]
fn avl_remove_with_balanced_child_uses_single_rotation() {
    // Bug: treating a right child with balance 0 as "RL" does a double
    // rotation and gives a different (and still unbalanced) shape.
    let mut tree: AvlTree<i32> = [2, 1, 4, 3, 5].into_iter().collect();
    assert!(tree.remove(&1));
    assert_eq!(tree.preorder(), vec![4, 2, 3, 5]);
    assert!(tree.validate());
}

#[test]
fn avl_height_updated_after_rotation_bottom_up() {
    // Bug: recomputing the new subtree root's height before the node that
    // moved below it uses a stale child height; validate() catches it.
    let mut tree = AvlTree::new();
    for x in 1..=31 {
        tree.insert(x);
        assert!(tree.validate(), "after inserting {x}");
    }
    assert_eq!(tree.height(), 5);
}

#[test]
fn rb_delete_fixup_handles_nil_x_with_parent() {
    // Bug: when the removed black node had no children, x is the sentinel;
    // the fix-up must still find x's parent (set by transplant) to reach
    // the sibling.
    let mut tree: RedBlackTree<i32> = (1..=10).collect();
    for x in [1, 3, 5, 7, 9] {
        assert!(tree.remove(&x));
        assert!(tree.validate(), "after removing {x}");
    }
    assert_eq!(tree.inorder(), vec![2, 4, 6, 8, 10]);
}

#[test]
fn rb_root_is_recoloured_black_after_insert_fixup() {
    // Bug: case 1 recolours the grandparent red; when that is the root it
    // must be painted black again at the end.
    let mut tree: RedBlackTree<i32> = [10, 5, 15].into_iter().collect();
    tree.insert(1);
    assert_eq!(tree.preorder_colors()[0], (10, Color::Black));
    assert!(tree.validate());
}
