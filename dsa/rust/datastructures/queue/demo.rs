//! # Queue and deque demo
//!
//! A runnable tour of the ring-buffer [`Queue`] (first in, first out,
//! including a wrap-around followed by a grow) and of the [`Deque`] variant
//! (push and pop at both ends, indexing), with the empty-queue error path.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example queue
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::queue::deque::Deque;
use dsa::datastructures::queue::Queue;

/// Runs the queue and the deque through their main operations.
fn main() {
    println!("== Queue (ring buffer) ==");
    let mut q = Queue::new();
    for job in ["a", "b", "c"] {
        q.enqueue(job);
    }
    println!(
        "enqueue a, b, c -> len {}, capacity {}, peek {:?}",
        q.len(),
        q.capacity(),
        q.peek()
    );
    println!("dequeue -> {:?} (first in, first out)", q.dequeue());
    println!("dequeue -> {:?}", q.dequeue());

    // The head has moved to slot 2, so the next values wrap around to slots
    // 0 and 1; the fifth value then forces a grow that must keep FIFO order.
    for job in ["d", "e", "f", "g"] {
        q.enqueue(job);
    }
    println!(
        "enqueue d, e, f, g (wraps, then grows) -> len {}, capacity {}",
        q.len(),
        q.capacity()
    );
    let mut drained = Vec::new();
    while let Ok(job) = q.dequeue() {
        drained.push(job);
    }
    println!("dequeue until empty -> {drained:?}");

    // Error path: an empty queue reports Empty instead of panicking.
    match q.dequeue() {
        Ok(v) => println!("dequeue on empty -> {v}"),
        Err(e) => println!("dequeue on empty -> error: {e}"),
    }

    println!();
    println!("== Deque (double-ended queue) ==");
    let mut d = Deque::new();
    d.push_back(2);
    d.push_front(1);
    d.push_back(3);
    d.push_front(0);
    println!(
        "push_back 2, push_front 1, push_back 3, push_front 0 -> {:?}",
        d.to_vec()
    );
    println!(
        "peek_front -> {:?}, peek_back -> {:?}",
        d.peek_front(),
        d.peek_back()
    );
    println!("get(2) -> {:?}", d.get(2));
    println!("pop_back -> {:?}", d.pop_back());
    println!("pop_front -> {:?}", d.pop_front());
    println!("now -> {:?} (len {})", d.to_vec(), d.len());
    match d.get(5) {
        Ok(v) => println!("get(5) -> {v}"),
        Err(e) => println!("get(5) -> error: {e}"),
    }
    let mut empty: Deque<i32> = Deque::new();
    match empty.pop_back() {
        Ok(v) => println!("pop_back on empty -> {v}"),
        Err(e) => println!("pop_back on empty -> error: {e}"),
    }
}
