//! `datastructures/linkedlist.json`, key `doubly`: operation scripts for
//! `DoublyLinkedList` (the singly list's `"cases"` key has its own file).
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::run_keyed_scripts;
use crate::support::{done, error, index_arg, index_or_minus_one, int_arg, result};
use dsa::datastructures::linkedlist::doubly::DoublyLinkedList;

#[test]
fn doubly_linked_list_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/linkedlist.json",
        "doubly",
        |_| DoublyLinkedList::<i64>::new(),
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
            "peek_back" => result(l.peek_back().copied()),
            "get" => index_arg(args, 1).map_or_else(error, |i| result(l.get(i).copied())),
            "insert" => index_arg(args, 1).map_or_else(error, |i| {
                result(l.insert(i, int_arg(args, 2)).map(|()| done()))
            }),
            "remove_at" => index_arg(args, 1).map_or_else(error, |i| result(l.remove_at(i))),
            "find" => index_or_minus_one(l.find(&int_arg(args, 1))),
            "remove" => l.remove(&int_arg(args, 1)).into(),
            "reverse" => {
                l.reverse();
                done()
            }
            "size" => l.len().into(),
            "to_list" => l.to_vec().into(),
            "to_list_reverse" => l.to_vec_reverse().into(),
            other => panic!("unknown doubly linked list operation {other}"),
        },
    );
    assert_eq!(cases, 7);
}
