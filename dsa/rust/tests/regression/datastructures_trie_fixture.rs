//! `datastructures/trie.json`: operation scripts for `Trie`.
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::{run_keyed_scripts, str_arg};
use dsa::datastructures::trie::Trie;

#[test]
fn trie_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/trie.json",
        "cases",
        |_| Trie::new(),
        |t, op, args| match op {
            "insert" => t.insert(str_arg(args, 1)).into(),
            "search" => t.search(str_arg(args, 1)).into(),
            "starts_with" => t.starts_with(str_arg(args, 1)).into(),
            "count_prefix" => t.count_prefix(str_arg(args, 1)).into(),
            "autocomplete" => t.autocomplete(str_arg(args, 1)).into(),
            "delete" => t.delete(str_arg(args, 1)).into(),
            "size" => t.len().into(),
            "node_count" => t.node_count().into(),
            other => panic!("unknown trie operation {other}"),
        },
    );
    assert_eq!(cases, 7);
}
