//! Shared fixtures for the five data structures. Each fixture is a list of
//! operation scripts; the closures below translate the snake_case operation
//! names into this crate's Rust API.

use crate::fixtures::{error, index_arg, index_or_minus_one, int_arg, result, run_scripts};
use dsa::datastructures::array::DynamicArray;
use dsa::datastructures::binarysearchtree::BinarySearchTree;
use dsa::datastructures::linkedlist::LinkedList;
use dsa::datastructures::queue::Queue;
use dsa::datastructures::stack::Stack;
use serde_json::Value;

/// Unit return value (`null` in the fixtures).
fn done() -> Value {
    Value::Null
}

#[test]
fn array_fixture() {
    run_scripts("array", DynamicArray::<i64>::new, |a, op, args| match op {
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
    });
}

#[test]
fn linkedlist_fixture() {
    run_scripts(
        "linkedlist",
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

#[test]
fn stack_fixture() {
    run_scripts("stack", Stack::<i64>::new, |s, op, args| match op {
        "push" => {
            s.push(int_arg(args, 1));
            done()
        }
        "pop" => result(s.pop()),
        "peek" => result(s.peek().copied()),
        "size" => s.len().into(),
        "is_empty" => s.is_empty().into(),
        other => panic!("unknown stack operation {other}"),
    });
}

#[test]
fn queue_fixture() {
    run_scripts("queue", Queue::<i64>::new, |q, op, args| match op {
        "enqueue" => {
            q.enqueue(int_arg(args, 1));
            done()
        }
        "dequeue" => result(q.dequeue()),
        "peek" => result(q.peek().copied()),
        "size" => q.len().into(),
        "is_empty" => q.is_empty().into(),
        other => panic!("unknown queue operation {other}"),
    });
}

#[test]
fn binarysearchtree_fixture() {
    run_scripts(
        "binarysearchtree",
        BinarySearchTree::<i64>::new,
        |t, op, args| match op {
            "insert" => t.insert(int_arg(args, 1)).into(),
            "contains" => t.contains(&int_arg(args, 1)).into(),
            "remove" => t.remove(&int_arg(args, 1)).into(),
            "min" => result(t.min().copied()),
            "max" => result(t.max().copied()),
            "height" => t.height().into(),
            "size" => t.len().into(),
            "inorder" => t.inorder().into(),
            "preorder" => t.preorder().into(),
            other => panic!("unknown BST operation {other}"),
        },
    );
}
