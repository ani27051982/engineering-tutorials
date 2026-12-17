//! `datastructures/balancedtree.json`: key `avl` (exact shapes through
//! `preorder`) and key `redblack` (exact shapes and colours through
//! `preorder_colors`, written as `[value, "R" | "B"]`).
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::run_keyed_scripts;
use crate::support::{int_arg, result};
use dsa::datastructures::balancedtree::avl::AvlTree;
use dsa::datastructures::balancedtree::redblack::RedBlackTree;
use serde_json::json;

#[test]
fn avl_tree_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/balancedtree.json",
        "avl",
        |_| AvlTree::<i64>::new(),
        |t, op, args| match op {
            "insert" => t.insert(int_arg(args, 1)).into(),
            "remove" => t.remove(&int_arg(args, 1)).into(),
            "contains" => t.contains(&int_arg(args, 1)).into(),
            "size" => t.len().into(),
            "height" => t.height().into(),
            "min" => result(t.min().copied()),
            "max" => result(t.max().copied()),
            "inorder" => t.inorder().into(),
            "preorder" => t.preorder().into(),
            "validate" => t.validate().into(),
            other => panic!("unknown AVL operation {other}"),
        },
    );
    assert_eq!(cases, 19);
}

#[test]
fn red_black_tree_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/balancedtree.json",
        "redblack",
        |_| RedBlackTree::<i64>::new(),
        |t, op, args| match op {
            "insert" => t.insert(int_arg(args, 1)).into(),
            "remove" => t.remove(&int_arg(args, 1)).into(),
            "contains" => t.contains(&int_arg(args, 1)).into(),
            "size" => t.len().into(),
            "height" => t.height().into(),
            "black_height" => t.black_height().into(),
            "min" => result(t.min().copied()),
            "max" => result(t.max().copied()),
            "inorder" => t.inorder().into(),
            "preorder_colors" => t
                .preorder_colors()
                .into_iter()
                .map(|(value, color)| json!([value, color.letter()]))
                .collect::<Vec<_>>()
                .into(),
            "validate" => t.validate().into(),
            other => panic!("unknown red-black operation {other}"),
        },
    );
    assert_eq!(cases, 25);
}
