//! `datastructures/binarytree.json`: key `cases` (operation scripts on a
//! tree built from `args = [level_order]`) and key `from_level_order`
//! (build, then `to_level_order`, or `"error"`).
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::{function_cases, run_keyed_scripts, some_or_error};
use crate::support::{done, error, field, int_arg};
use dsa::datastructures::binarytree::BinaryTree;
use serde_json::Value;

/// A JSON level-order list such as `[1, null, 2]`.
fn level_order(value: &Value) -> Vec<Option<i64>> {
    value
        .as_array()
        .unwrap_or_else(|| panic!("expected a list, got {value}"))
        .iter()
        .map(Value::as_i64)
        .collect()
}

#[test]
fn binary_tree_operations_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/binarytree.json",
        "cases",
        |args| {
            BinaryTree::from_level_order(&level_order(&args[0]))
                .expect("fixture trees are valid level-order lists")
        },
        |t, op, args| match op {
            "size" => t.len().into(),
            "height" => t.height().into(),
            "preorder" => t.preorder().into(),
            "inorder" => t.inorder().into(),
            "postorder" => t.postorder().into(),
            "preorder_iterative" => t.preorder_iterative().into(),
            "inorder_iterative" => t.inorder_iterative().into(),
            "postorder_iterative" => t.postorder_iterative().into(),
            "level_order" => t.level_order().into(),
            "to_level_order" => t.to_level_order().into(),
            "mirror" => {
                t.mirror();
                done()
            }
            "lca" => some_or_error(t.lca(&int_arg(args, 1), &int_arg(args, 2)).copied()),
            other => panic!("unknown binary tree operation {other}"),
        },
    );
    assert_eq!(cases, 10);
}

#[test]
fn binary_tree_from_level_order_fixture() {
    let cases = function_cases("datastructures/binarytree.json", "from_level_order");
    for case in &cases {
        let input = level_order(field(case, "level_order"));
        let got = match BinaryTree::from_level_order(&input) {
            Ok(tree) => Value::from(tree.to_level_order()),
            Err(_) => error(),
        };
        assert_eq!(&got, field(case, "expected"), "level order {input:?}");
    }
    assert_eq!(cases.len(), 15);
}
