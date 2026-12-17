//! `datastructures/linkedlist.json`: operation scripts for `LinkedList`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{done, index_or_minus_one, int_arg, result, run_scripts};
use dsa::datastructures::linkedlist::LinkedList;

#[test]
fn linkedlist_fixture() {
    run_scripts(
        "datastructures/linkedlist.json",
        LinkedList::<i64>::new,
        |l, op, args| match op {
            "push_front" => {
                l.push_front(int_arg(args, 1));
                done()
            }
            "push_back" => {
                l.push_back(int_arg(args, 1));
                done()
            }
            "pop_front" => result(l.pop_front()),
            "pop_back" => result(l.pop_back()),
            "peek_front" => result(l.peek_front().copied()),
            "find" => index_or_minus_one(l.find(&int_arg(args, 1))),
            "remove" => l.remove(&int_arg(args, 1)).into(),
            "reverse" => {
                l.reverse();
                done()
            }
            "size" => l.len().into(),
            "to_list" => l.to_vec().into(),
            other => panic!("unknown linked list operation {other}"),
        },
    );
}
