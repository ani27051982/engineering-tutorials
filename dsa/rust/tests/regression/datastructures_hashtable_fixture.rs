//! `datastructures/hashtable.json`: the same scripts for separate chaining
//! (key `chaining`) and linear probing (key `linearprobing`). `get` of a
//! missing key is `None` in Rust and `"error"` in the fixtures.
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::{run_keyed_scripts, some_or_error};
use crate::support::int_arg;
use dsa::datastructures::hashtable::chaining::ChainingHashTable;
use dsa::datastructures::hashtable::linearprobing::LinearProbingHashTable;
use serde_json::{json, Value};

/// One script step for either table type: both have the same method names,
/// so a macro saves writing the match twice without a shared trait.
macro_rules! apply {
    ($table:expr, $op:expr, $args:expr) => {{
        let (t, args) = ($table, $args);
        match $op {
            "put" => Value::from(t.put(int_arg(args, 1), int_arg(args, 2))),
            "get" => some_or_error(t.get(int_arg(args, 1)).copied()),
            "contains" => t.contains(int_arg(args, 1)).into(),
            "remove" => t.remove(int_arg(args, 1)).into(),
            "size" => t.len().into(),
            "is_empty" => t.is_empty().into(),
            "capacity" => t.capacity().into(),
            "keys" => t.keys().into(),
            "items" => t
                .items()
                .into_iter()
                .map(|(k, v)| json!([k, v]))
                .collect::<Vec<_>>()
                .into(),
            other => panic!("unknown hash table operation {other}"),
        }
    }};
}

#[test]
fn chaining_hash_table_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/hashtable.json",
        "chaining",
        |_| ChainingHashTable::<i64>::new(),
        |t, op, args| apply!(t, op, args),
    );
    assert_eq!(cases, 9);
}

#[test]
fn linear_probing_hash_table_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/hashtable.json",
        "linearprobing",
        |_| LinearProbingHashTable::<i64>::new(),
        |t, op, args| apply!(t, op, args),
    );
    assert_eq!(cases, 9);
}
