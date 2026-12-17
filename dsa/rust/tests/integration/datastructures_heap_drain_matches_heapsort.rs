//! Heap + sorting: draining a min-heap is heap sort, so it must equal the
//! sorting lessons' `heap_sort` and `merge_sort`; a max-heap drains the
//! same values in reverse. The priority queue, given the values as
//! priorities, is a *stable* heap sort.
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::sorting::heapsort::heap_sort;
use dsa::algorithms::sorting::mergesort::{merge_sort, merge_sort_by_key};
use dsa::datastructures::heap::priorityqueue::PriorityQueue;
use dsa::datastructures::heap::{MaxHeap, MinHeap};

#[test]
fn min_heap_drain_equals_heap_sort_and_merge_sort() {
    let mut rng = SplitMix64::new(101);
    for _ in 0..60 {
        let len = rng.index(120);
        let values = rng.vec(len, -40, 40);
        // Half the time push one by one, half the time heapify in O(n).
        let mut heap = MinHeap::new();
        if len % 2 == 0 {
            values.iter().for_each(|&v| heap.push(v));
        } else {
            heap.heapify(values.clone());
        }
        let drained = heap.drain();
        assert_eq!(drained, heap_sort(&values));
        assert_eq!(drained, merge_sort(&values));
        assert!(heap.is_empty());
    }
}

#[test]
fn max_heap_drain_is_the_reverse() {
    let mut rng = SplitMix64::new(102);
    for _ in 0..40 {
        let len = rng.index(100);
        let values = rng.vec(len, -1000, 1000);
        let mut heap: MaxHeap<i64> = values.iter().copied().collect();
        let mut expected = heap_sort(&values);
        expected.reverse();
        assert_eq!(heap.drain(), expected);
    }
}

#[test]
fn priority_queue_is_a_stable_sort() {
    let mut rng = SplitMix64::new(103);
    for _ in 0..40 {
        let len = rng.index(80);
        // Few distinct priorities, so ties are everywhere.
        let items: Vec<(i64, usize)> = (0..len).map(|i| (rng.range(0, 4), i)).collect();
        let mut queue = PriorityQueue::new();
        for &(priority, id) in &items {
            queue.push(priority, id);
        }
        // merge sort is stable: equal priorities keep their input order.
        assert_eq!(queue.drain(), merge_sort_by_key(&items, |&(p, _)| p));
    }
}
