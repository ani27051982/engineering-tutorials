//! `datastructures/queue.json`, key `deque`: operation scripts for `Deque`
//! (the FIFO queue's `"cases"` key has its own file).
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::run_keyed_scripts;
use crate::support::{done, error, index_arg, int_arg, result};
use dsa::datastructures::queue::deque::Deque;

#[test]
fn deque_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/queue.json",
        "deque",
        |_| Deque::<i64>::new(),
        |d, op, args| match op {
            "push_front" => {
                d.push_front(int_arg(args, 1));
                done()
            }
            "push_back" => {
                d.push_back(int_arg(args, 1));
                done()
            }
            "pop_front" => result(d.pop_front()),
            "pop_back" => result(d.pop_back()),
            "peek_front" => result(d.peek_front().copied()),
            "peek_back" => result(d.peek_back().copied()),
            "get" => index_arg(args, 1).map_or_else(error, |i| result(d.get(i).copied())),
            "size" => d.len().into(),
            "is_empty" => d.is_empty().into(),
            "capacity" => d.capacity().into(),
            "to_list" => d.to_vec().into(),
            other => panic!("unknown deque operation {other}"),
        },
    );
    assert_eq!(cases, 6);
}
