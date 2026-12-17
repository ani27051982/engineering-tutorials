//! `datastructures/disjointset.json`: operation scripts for `DisjointSet`,
//! built with `args = [n]`. The fixtures compare the roots `find` returns,
//! which pins down the exact union-by-rank rule.
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::run_keyed_scripts;
use crate::support::{error, index_arg, result, uint};
use dsa::datastructures::disjointset::DisjointSet;

#[test]
fn disjoint_set_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/disjointset.json",
        "cases",
        |args| DisjointSet::new(uint(&args[0])),
        |s, op, args| {
            let element = |k| index_arg(args, k);
            match op {
                "find" => element(1).map_or_else(error, |x| result(s.find(x))),
                "size_of" => element(1).map_or_else(error, |x| result(s.size_of(x))),
                "union" | "connected" => match (element(1), element(2)) {
                    (Some(a), Some(b)) if op == "union" => result(s.union(a, b)),
                    (Some(a), Some(b)) => result(s.connected(a, b)),
                    _ => error(),
                },
                "count" => s.count().into(),
                "groups" => s.groups().into(),
                other => panic!("unknown disjoint set operation {other}"),
            }
        },
    );
    assert_eq!(cases, 7);
}
