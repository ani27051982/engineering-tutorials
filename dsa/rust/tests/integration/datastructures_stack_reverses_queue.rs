//! Stack + queue: reverse a queue by draining it into the tutorial stack
//! and back (FIFO into LIFO).
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::queue::Queue;
use dsa::datastructures::stack::Stack;

/// Reverses a queue in place using a stack: drain FIFO into LIFO, then back.
fn reverse_queue<T>(queue: &mut Queue<T>) {
    let mut stack = Stack::new();
    while let Ok(item) = queue.dequeue() {
        stack.push(item);
    }
    while let Ok(item) = stack.pop() {
        queue.enqueue(item);
    }
}

#[test]
fn reverse_a_queue_with_the_tutorial_stack() {
    for len in [0, 1, 2, 3, 4, 5, 17, 100] {
        let mut queue = Queue::new();
        for x in 0..len {
            queue.enqueue(x);
        }
        reverse_queue(&mut queue);
        let drained: Vec<i32> = std::iter::from_fn(|| queue.dequeue().ok()).collect();
        assert_eq!(drained, (0..len).rev().collect::<Vec<_>>());
    }
}

#[test]
fn reversing_twice_restores_a_wrapped_queue() {
    let mut queue = Queue::new();
    // Advance the head so the buffer is wrapped before we start.
    for x in 0..3 {
        queue.enqueue(x);
    }
    queue.dequeue().unwrap();
    queue.dequeue().unwrap();
    for x in 3..9 {
        queue.enqueue(x);
    }
    reverse_queue(&mut queue);
    reverse_queue(&mut queue);
    let drained: Vec<i32> = std::iter::from_fn(|| queue.dequeue().ok()).collect();
    assert_eq!(drained, (2..9).collect::<Vec<_>>());
}
