//! Linear containers working together: stack + queue, and a round trip
//! linked list -> dynamic array -> merge sort -> linked list.

use crate::support::SplitMix64;
use dsa::algorithms::sorting::merge_sort;
use dsa::datastructures::array::DynamicArray;
use dsa::datastructures::linkedlist::LinkedList;
use dsa::datastructures::queue::Queue;
use dsa::datastructures::stack::Stack;
use dsa::DsaError;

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

#[test]
fn linked_list_to_array_to_merge_sort_round_trip() -> Result<(), DsaError> {
    let mut rng = SplitMix64::new(11);
    for _ in 0..30 {
        let len = rng.index(50);
        let values = rng.vec(len, -100, 100);

        let mut list = LinkedList::new();
        for &v in &values {
            list.push_back(v);
        }
        // List -> array by draining from the front, which empties the list.
        let mut array = DynamicArray::new();
        while let Ok(v) = list.pop_front() {
            array.push(v);
        }
        assert!(list.is_empty());
        assert_eq!(array.to_vec(), values);
        assert!(array.capacity() >= array.len());

        let sorted = merge_sort(&array.to_vec());
        // Back into a list, then reverse it: it must come out descending.
        let mut back: LinkedList<i64> = sorted.iter().copied().collect();
        assert_eq!(back.to_vec(), sorted);
        back.reverse();
        let mut descending = sorted.clone();
        descending.reverse();
        assert_eq!(back.to_vec(), descending);
        if let Some(first) = sorted.first() {
            assert_eq!(back.pop_back()?, *first);
        }
    }
    Ok(())
}
