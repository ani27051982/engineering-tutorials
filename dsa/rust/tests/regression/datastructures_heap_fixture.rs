//! `datastructures/heap.json`: keys `minheap` and `maxheap` (the same
//! scripts) and `priorityqueue` (pairs `[priority, value]`).
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::{run_keyed_scripts, str_arg};
use crate::support::{done, int_arg, ints, result};
use dsa::datastructures::heap::priorityqueue::PriorityQueue;
use dsa::datastructures::heap::{MaxHeap, MinHeap};
use serde_json::{json, Value};

macro_rules! apply_heap {
    ($heap:expr, $op:expr, $args:expr) => {{
        let (h, args) = ($heap, $args);
        match $op {
            "push" => {
                h.push(int_arg(args, 1));
                done()
            }
            "pop" => result(h.pop()),
            "peek" => result(h.peek().copied()),
            "heapify" => {
                h.heapify(ints(&args[1]));
                done()
            }
            "drain" => h.drain().into(),
            "size" => h.len().into(),
            "is_empty" => h.is_empty().into(),
            other => panic!("unknown heap operation {other}"),
        }
    }};
}

#[test]
fn min_heap_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/heap.json",
        "minheap",
        |_| MinHeap::<i64>::new(),
        |h, op, args| apply_heap!(h, op, args),
    );
    assert_eq!(cases, 6);
}

#[test]
fn max_heap_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/heap.json",
        "maxheap",
        |_| MaxHeap::<i64>::new(),
        |h, op, args| apply_heap!(h, op, args),
    );
    assert_eq!(cases, 6);
}

/// `(priority, value)` as the fixtures' `[priority, value]`.
fn pair(priority: i64, value: &str) -> Value {
    json!([priority, value])
}

#[test]
fn priority_queue_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/heap.json",
        "priorityqueue",
        |_| PriorityQueue::<String>::new(),
        |q, op, args| match op {
            "push" => {
                q.push(int_arg(args, 1), str_arg(args, 2).to_owned());
                done()
            }
            "pop" => result(q.pop().map(|(p, v)| pair(p, &v))),
            "peek" => result(q.peek().map(|(p, v)| pair(p, v))),
            "drain" => q
                .drain()
                .into_iter()
                .map(|(p, v)| pair(p, &v))
                .collect::<Vec<_>>()
                .into(),
            "size" => q.len().into(),
            "is_empty" => q.is_empty().into(),
            other => panic!("unknown priority queue operation {other}"),
        },
    );
    assert_eq!(cases, 6);
}
