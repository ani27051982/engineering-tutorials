//! `datastructures/binarysearchtree.json`: operation scripts for
//! `BinarySearchTree`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{int_arg, result, run_scripts};
use dsa::datastructures::binarysearchtree::BinarySearchTree;

#[test]
fn binarysearchtree_fixture() {
    run_scripts(
        "datastructures/binarysearchtree.json",
        BinarySearchTree::<i64>::new,
        |t, op, args| match op {
            "insert" => t.insert(int_arg(args, 1)).into(),
            "contains" => t.contains(&int_arg(args, 1)).into(),
            "remove" => t.remove(&int_arg(args, 1)).into(),
            "min" => result(t.min().copied()),
            "max" => result(t.max().copied()),
            "height" => t.height().into(),
            "size" => t.len().into(),
            "inorder" => t.inorder().into(),
            "preorder" => t.preorder().into(),
            other => panic!("unknown BST operation {other}"),
        },
    );
}
