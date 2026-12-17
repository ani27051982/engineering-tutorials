//! `datastructures/rangequery.json`: keys `segmenttree` and `fenwicktree`,
//! each built with `args = [values]`. Negative indices cannot be `usize`,
//! so the conversion reports `"error"`.
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::run_keyed_scripts;
use crate::support::{done, error, index_arg, int_arg, ints, result};
use dsa::datastructures::rangequery::fenwicktree::FenwickTree;
use dsa::datastructures::rangequery::segmenttree::SegmentTree;
use serde_json::Value;

/// Both endpoints of a range argument, if both are non-negative.
fn range(args: &[Value]) -> Option<(usize, usize)> {
    Some((index_arg(args, 1)?, index_arg(args, 2)?))
}

#[test]
fn segment_tree_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/rangequery.json",
        "segmenttree",
        |args| SegmentTree::new(&ints(&args[0])),
        |t, op, args| match op {
            "range_sum" => range(args).map_or_else(error, |(l, r)| result(t.range_sum(l, r))),
            "range_min" => range(args).map_or_else(error, |(l, r)| result(t.range_min(l, r))),
            "update" => index_arg(args, 1).map_or_else(error, |i| {
                result(t.update(i, int_arg(args, 2)).map(|()| done()))
            }),
            "get" => index_arg(args, 1).map_or_else(error, |i| result(t.get(i))),
            "size" => t.len().into(),
            "to_list" => t.to_vec().into(),
            other => panic!("unknown segment tree operation {other}"),
        },
    );
    assert_eq!(cases, 5);
}

#[test]
fn fenwick_tree_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/rangequery.json",
        "fenwicktree",
        |args| FenwickTree::new(&ints(&args[0])),
        |t, op, args| match op {
            "prefix_sum" => index_arg(args, 1).map_or_else(error, |i| result(t.prefix_sum(i))),
            "range_sum" => range(args).map_or_else(error, |(l, r)| result(t.range_sum(l, r))),
            "add" => index_arg(args, 1).map_or_else(error, |i| {
                result(t.add(i, int_arg(args, 2)).map(|()| done()))
            }),
            "update" => index_arg(args, 1).map_or_else(error, |i| {
                result(t.update(i, int_arg(args, 2)).map(|()| done()))
            }),
            "get" => index_arg(args, 1).map_or_else(error, |i| result(t.get(i))),
            "size" => t.len().into(),
            "to_list" => t.to_vec().into(),
            other => panic!("unknown Fenwick tree operation {other}"),
        },
    );
    assert_eq!(cases, 5);
}
