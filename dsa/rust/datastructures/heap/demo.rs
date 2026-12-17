//! # Heaps and priority queue demo
//!
//! A runnable tour of [`MinHeap`], [`MaxHeap`] and the stable
//! [`PriorityQueue`]: push, peek, pop, bottom-up `heapify`, `drain` (which
//! is heap sort), equal priorities leaving in insertion order, and popping
//! an empty heap, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example heap
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::heap::priorityqueue::PriorityQueue;
use dsa::datastructures::heap::{MaxHeap, MinHeap};

/// Exercises the min-heap, the max-heap and the priority queue.
fn main() {
    println!("== Min-heap ==");
    let mut min = MinHeap::new();
    for x in [5, 3, 8, 1] {
        min.push(x);
    }
    println!(
        "push 5, 3, 8, 1 -> peek {:?}, len {}",
        min.peek(),
        min.len()
    );
    println!("pop -> {:?}", min.pop());
    println!("pop -> {:?}", min.pop());
    // heapify builds the heap bottom-up in O(n) instead of n pushes.
    min.heapify(vec![9, 4, 7, 1, 6]);
    println!("heapify [9, 4, 7, 1, 6] -> peek {:?}", min.peek());
    // Popping everything yields ascending order: that is heap sort.
    println!("drain -> {:?}", min.drain());
    match min.pop() {
        Ok(v) => println!("pop on empty -> {v}"),
        Err(e) => println!("pop on empty -> error: {e}"),
    }

    println!();
    println!("== Max-heap ==");
    let mut max: MaxHeap<i32> = [5, 3, 8, 1].into_iter().collect();
    println!("collect [5, 3, 8, 1] -> peek {:?}", max.peek());
    println!("pop -> {:?}", max.pop());
    max.push(4);
    println!("push 4, drain -> {:?}", max.drain());

    println!();
    println!("== Priority queue (lowest number first, stable) ==");
    let mut queue = PriorityQueue::new();
    queue.push(2, "write tests");
    queue.push(1, "fix the build");
    queue.push(2, "write docs");
    queue.push(3, "tidy up");
    println!(
        "push (2 tests), (1 build), (2 docs), (3 tidy) -> peek {:?}",
        queue.peek()
    );
    println!("pop -> {:?}", queue.pop());
    // Same priority: the entry pushed first leaves first.
    println!("pop -> {:?} (pushed before \"write docs\")", queue.pop());
    println!("drain -> {:?}", queue.drain());
    match queue.peek() {
        Ok(v) => println!("peek on empty -> {v:?}"),
        Err(e) => println!("peek on empty -> error: {e}"),
    }
}
