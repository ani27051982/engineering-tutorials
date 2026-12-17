//! `datastructures/stack.json`: operation scripts for `Stack`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{done, int_arg, result, run_scripts};
use dsa::datastructures::stack::Stack;

#[test]
fn stack_fixture() {
    run_scripts(
        "datastructures/stack.json",
        Stack::<i64>::new,
        |s, op, args| match op {
            "push" => {
                s.push(int_arg(args, 1));
                done()
            }
            "pop" => result(s.pop()),
            "peek" => result(s.peek().copied()),
            "size" => s.len().into(),
            "is_empty" => s.is_empty().into(),
            other => panic!("unknown stack operation {other}"),
        },
    );
}
