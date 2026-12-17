//! `datastructures/queue.json`: operation scripts for the circular-buffer
//! `Queue`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{done, int_arg, result, run_scripts};
use dsa::datastructures::queue::Queue;

#[test]
fn queue_fixture() {
    run_scripts(
        "datastructures/queue.json",
        Queue::<i64>::new,
        |q, op, args| match op {
            "enqueue" => {
                q.enqueue(int_arg(args, 1));
                done()
            }
            "dequeue" => result(q.dequeue()),
            "peek" => result(q.peek().copied()),
            "size" => q.len().into(),
            "is_empty" => q.is_empty().into(),
            other => panic!("unknown queue operation {other}"),
        },
    );
}
