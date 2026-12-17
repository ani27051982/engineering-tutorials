//! `datastructures/array.json`: operation scripts for `DynamicArray`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{done, error, index_arg, index_or_minus_one, int_arg, result, run_scripts};
use dsa::datastructures::array::DynamicArray;

#[test]
fn array_fixture() {
    run_scripts(
        "datastructures/array.json",
        DynamicArray::<i64>::new,
        |a, op, args| match op {
            "push" => {
                a.push(int_arg(args, 1));
                done()
            }
            "get" => match index_arg(args, 1) {
                Some(i) => result(a.get(i).copied()),
                None => error(),
            },
            "set" => match index_arg(args, 1) {
                Some(i) => result(a.set(i, int_arg(args, 2)).map(|()| done())),
                None => error(),
            },
            "insert" => match index_arg(args, 1) {
                Some(i) => result(a.insert(i, int_arg(args, 2)).map(|()| done())),
                None => error(),
            },
            "remove" => match index_arg(args, 1) {
                Some(i) => result(a.remove(i)),
                None => error(),
            },
            "index_of" => index_or_minus_one(a.index_of(&int_arg(args, 1))),
            "size" => a.len().into(),
            "capacity" => a.capacity().into(),
            "to_list" => a.to_vec().into(),
            other => panic!("unknown array operation {other}"),
        },
    );
}
