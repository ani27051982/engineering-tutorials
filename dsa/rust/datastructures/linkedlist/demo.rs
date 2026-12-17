//! # Linked lists demo
//!
//! A runnable tour of the three linked lists in this lesson: the singly
//! linked [`LinkedList`] (push at both ends, find, remove, reverse), the
//! [`DoublyLinkedList`] (insert by index, walk backwards) and the
//! [`CircularLinkedList`] (rotate, cycle, the Josephus problem), plus the
//! empty-list and bad-index error paths.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example linkedlist
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use std::num::NonZeroUsize;

use dsa::datastructures::linkedlist::circular::CircularLinkedList;
use dsa::datastructures::linkedlist::doubly::DoublyLinkedList;
use dsa::datastructures::linkedlist::LinkedList;

/// Exercises the singly, doubly and circular lists one after the other.
fn main() {
    println!("== Singly linked list ==");
    let mut list = LinkedList::new();
    list.push_back(2);
    list.push_front(1);
    list.push_back(3);
    list.push_back(4);
    println!(
        "push_back 2, push_front 1, push_back 3, 4 -> {:?}",
        list.to_vec()
    );
    println!("peek_front -> {:?}", list.peek_front());
    println!("find(3) -> {:?}", list.find(&3));
    println!("remove(2) -> {}, now {:?}", list.remove(&2), list.to_vec());
    // reverse re-points every `next` link in one pass; nothing is copied.
    list.reverse();
    println!("reverse -> {:?}", list.to_vec());
    // pop_back must walk to the node before the tail: O(n) in a singly list.
    println!("pop_back -> {:?}", list.pop_back());
    println!("pop_front -> {:?}", list.pop_front());
    println!("pop_front -> {:?}", list.pop_front());
    match list.pop_front() {
        Ok(v) => println!("pop_front on empty -> {v}"),
        Err(e) => println!("pop_front on empty -> error: {e}"),
    }

    println!();
    println!("== Doubly linked list ==");
    let mut doubly: DoublyLinkedList<i32> = [1, 2, 4].into_iter().collect();
    doubly.insert(2, 3).expect("2 is in 0..=len");
    println!("collect [1, 2, 4], insert(2, 3) -> {:?}", doubly.to_vec());
    // The prev links make the backwards walk as cheap as the forwards one.
    println!("to_vec_reverse -> {:?}", doubly.to_vec_reverse());
    println!(
        "pop_back -> {:?} (O(1) thanks to prev links)",
        doubly.pop_back()
    );
    println!(
        "remove_at(0) -> {:?}, now {:?}",
        doubly.remove_at(0),
        doubly.to_vec()
    );
    match doubly.get(7) {
        Ok(v) => println!("get(7) -> {v}"),
        Err(e) => println!("get(7) -> error: {e}"),
    }

    println!();
    println!("== Circular linked list ==");
    let mut ring: CircularLinkedList<i32> = (1..=5).collect();
    println!("collect 1..=5 -> {:?}", ring.to_vec());
    ring.rotate(2);
    println!("rotate(2) -> {:?}", ring.to_vec());
    // The tail links back to the head, so a walk never runs off the end.
    println!("cycle(7) -> {:?}", ring.cycle(7));
    let mut people: CircularLinkedList<i32> = (1..=7).collect();
    let k = NonZeroUsize::new(3).expect("3 is not zero");
    println!("josephus(7 people, every 3rd) -> {:?}", people.josephus(k));
    println!("after josephus the ring is empty -> {}", people.is_empty());
    match people.peek_front() {
        Ok(v) => println!("peek_front on empty -> {v}"),
        Err(e) => println!("peek_front on empty -> error: {e}"),
    }
}
