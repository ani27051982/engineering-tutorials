//! Named regressions for the heaps and the priority queue.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::heap::priorityqueue::PriorityQueue;
use dsa::datastructures::heap::{MaxHeap, MinHeap};

#[test]
fn heap_pop_last_element() {
    // Bug: swapping the root with the last element and sifting down after
    // removing the only element touches a slot that no longer exists.
    let mut min = MinHeap::new();
    min.push(3);
    assert_eq!(min.pop(), Ok(3));
    assert!(min.pop().is_err());
    let mut max = MaxHeap::new();
    max.push(3);
    assert_eq!(max.pop(), Ok(3));
    assert!(max.is_empty());
}

#[test]
fn heap_sift_down_picks_smaller_child() {
    // Bug: always swapping with the left child puts 5 above 2 here.
    let mut min = MinHeap::new();
    min.heapify(vec![1, 5, 2, 9, 6, 3]);
    assert_eq!(min.drain(), vec![1, 2, 3, 5, 6, 9]);
    // ...and the larger child for a max-heap.
    let mut max = MaxHeap::new();
    max.heapify(vec![9, 2, 5, 1, 0, 4]);
    assert_eq!(max.drain(), vec![9, 5, 4, 2, 1, 0]);
}

#[test]
fn priority_queue_equal_priorities_are_fifo() {
    // Bug: a plain heap of (priority, value) scrambles equal priorities.
    let mut queue = PriorityQueue::new();
    let names = ["a", "b", "c", "d", "e", "f", "g", "h", "i", "j"];
    for name in names {
        queue.push(1, name);
    }
    let order: Vec<&str> = queue.drain().into_iter().map(|(_, v)| v).collect();
    assert_eq!(order, names);
}
