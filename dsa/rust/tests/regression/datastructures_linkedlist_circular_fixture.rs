//! `datastructures/linkedlist.json`, key `circular`: operation scripts for
//! `CircularLinkedList`. Negative `k`/`n` and `josephus(0)` cannot be
//! passed to the Rust API (`usize`, `NonZeroUsize`), so the conversion
//! itself reports `"error"`.
//!
//! Author: Animesh Kumar Dubey

use crate::datastructures_ds_replay::run_keyed_scripts;
use crate::support::{done, error, index_arg, index_or_minus_one, int_arg, result};
use dsa::datastructures::linkedlist::circular::CircularLinkedList;
use std::num::NonZeroUsize;

#[test]
fn circular_linked_list_fixture() {
    let cases = run_keyed_scripts(
        "datastructures/linkedlist.json",
        "circular",
        |_| CircularLinkedList::<i64>::new(),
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
            "peek_front" => result(l.peek_front().copied()),
            "peek_back" => result(l.peek_back().copied()),
            "rotate" => index_arg(args, 1).map_or_else(error, |k| {
                l.rotate(k);
                done()
            }),
            "cycle" => index_arg(args, 1).map_or_else(error, |n| l.cycle(n).into()),
            "josephus" => index_arg(args, 1)
                .and_then(NonZeroUsize::new)
                .map_or_else(error, |k| l.josephus(k).into()),
            "find" => index_or_minus_one(l.find(&int_arg(args, 1))),
            "remove" => l.remove(&int_arg(args, 1)).into(),
            "size" => l.len().into(),
            "to_list" => l.to_vec().into(),
            other => panic!("unknown circular list operation {other}"),
        },
    );
    assert_eq!(cases, 9);
}
