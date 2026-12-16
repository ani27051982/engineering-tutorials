//! Named regressions: one test per bug that is easy to reintroduce. Each
//! test name states the bug it guards against, and the comment says how the
//! buggy version would fail.

use dsa::algorithms::dynamicprogramming::{fibonacci_bottom_up, fibonacci_memo, knapsack};
use dsa::algorithms::graph::Graph;
use dsa::algorithms::searching::binary_search;
use dsa::algorithms::sorting::quick_sort;
use dsa::datastructures::array::DynamicArray;
use dsa::datastructures::binarysearchtree::BinarySearchTree;
use dsa::datastructures::linkedlist::LinkedList;
use dsa::datastructures::queue::Queue;

/// Runs `job` on a thread with a deliberately small stack, so that
/// unbounded recursion fails here instead of passing by luck on a big stack.
fn with_small_stack(job: impl FnOnce() + Send + 'static) {
    std::thread::Builder::new()
        .stack_size(256 * 1024)
        .spawn(job)
        .expect("spawn test thread")
        .join()
        .expect("job panicked or overflowed its stack");
}

#[test]
fn quick_sort_on_10000_sorted_elements_does_not_overflow_the_stack() {
    // Bug: first-element pivot + recursing on both sides gives depth n on
    // sorted input. Median-of-three and recursing on the smaller side keep
    // the depth near log2(n) = 14, far inside a 256 KiB stack.
    with_small_stack(|| {
        let sorted: Vec<i64> = (0..10_000).collect();
        let reversed: Vec<i64> = sorted.iter().rev().copied().collect();
        assert_eq!(quick_sort(&sorted), sorted);
        assert_eq!(quick_sort(&reversed), sorted);
    });
}

#[test]
fn quick_sort_on_10000_equal_elements_is_not_quadratic_or_deep() {
    // Bug: a two-way partition puts every equal key on one side, which is
    // O(n^2) time and depth n. The three-way partition finishes in one pass.
    with_small_stack(|| {
        let equal = vec![7_i64; 10_000];
        assert_eq!(quick_sort(&equal), equal);
    });
}

#[test]
fn queue_wrap_then_grow_keeps_fifo_order() {
    // Bug: growing by copying slots 0..cap verbatim, instead of unrolling
    // from `head`, puts the wrapped tail elements in front of the head ones.
    let mut queue = Queue::new();
    for x in [1, 2, 3] {
        queue.enqueue(x);
    }
    queue.dequeue().unwrap();
    queue.dequeue().unwrap();
    for x in 4..=8 {
        queue.enqueue(x); // wraps, then grows from 4 to 8 slots
    }
    let drained: Vec<i32> = std::iter::from_fn(|| queue.dequeue().ok()).collect();
    assert_eq!(drained, vec![3, 4, 5, 6, 7, 8]);
}

#[test]
fn bst_remove_root_with_two_children_uses_in_order_successor() {
    // Bug: replacing the root with the left child (or the predecessor)
    // changes the shape, so the pre-order no longer matches every language.
    let mut tree: BinarySearchTree<i32> = [50, 30, 70, 20, 40, 60, 80, 65].into_iter().collect();
    assert!(tree.remove(&50));
    assert_eq!(tree.preorder(), vec![60, 30, 20, 40, 70, 65, 80]);
    assert_eq!(tree.len(), 7);
    assert!(!tree.contains(&50));
}

#[test]
fn bst_with_10000_sorted_inserts_does_not_overflow_the_stack() {
    // Bug: recursive traversals and the derived recursive Drop go one stack
    // frame per level, and sorted inserts make the tree 10,000 levels deep.
    with_small_stack(|| {
        let tree: BinarySearchTree<u32> = (0..10_000).collect();
        assert_eq!(tree.height(), 10_000);
        assert_eq!(tree.inorder().len(), 10_000);
        assert_eq!(tree.preorder().len(), 10_000);
        drop(tree);
    });
}

#[test]
fn linked_list_pop_back_to_empty_clears_tail() {
    // Bug: leaving `tail` pointing at the freed node makes the next
    // push_back link from garbage, so the new element is lost.
    let mut list = LinkedList::new();
    list.push_back(1);
    list.push_back(2);
    list.pop_back().unwrap();
    list.pop_back().unwrap();
    list.push_back(3);
    assert_eq!(list.to_vec(), vec![3]);
    assert_eq!(list.pop_front(), Ok(3));
    assert!(list.is_empty());
}

#[test]
fn linked_list_reverse_updates_tail() {
    // Bug: reversing links but not swapping head and tail makes push_back
    // append after the old tail, which is now the first node.
    let mut list: LinkedList<i32> = [1, 2, 3].into_iter().collect();
    list.reverse();
    list.push_back(0);
    assert_eq!(list.to_vec(), vec![3, 2, 1, 0]);
}

#[test]
fn dynamic_array_rejected_insert_does_not_grow() {
    // Bug: growing before validating the index means a failed insert still
    // doubles the capacity, which shows up in the `capacity` fixtures.
    let mut array: DynamicArray<i32> = [1, 2, 3, 4].into_iter().collect();
    assert!(array.insert(9, 0).is_err());
    assert_eq!(array.capacity(), 4);
    assert_eq!(array.to_vec(), vec![1, 2, 3, 4]);
}

#[test]
fn binary_search_returns_leftmost_duplicate_not_any_match() {
    // Bug: the "return as soon as a[mid] == target" version returns the
    // middle copy (index 3 here) instead of the first one.
    let values = [1, 2, 2, 2, 2, 2, 3];
    assert_eq!(binary_search(&values, &2), Some(1));
}

#[test]
fn fibonacci_70_is_exact_and_93_does_not_overflow() {
    // Bug: computing in f64 loses precision past 2^53; computing one step
    // past the answer overflows u64 at n = 93.
    assert_eq!(fibonacci_bottom_up(70), Some(190_392_490_709_135));
    assert_eq!(fibonacci_memo(70), Some(190_392_490_709_135));
    assert_eq!(fibonacci_bottom_up(93), Some(12_200_160_415_121_876_738));
    assert_eq!(fibonacci_memo(93), Some(12_200_160_415_121_876_738));
}

#[test]
fn knapsack_counts_each_item_once() {
    // Bug: looping capacity upwards turns 0/1 knapsack into the unbounded
    // version and reuses the single item (value 30 instead of 10).
    assert_eq!(knapsack(&[1], &[10], 3), Ok(10));
}

#[test]
fn bfs_marks_vertices_when_enqueued_not_when_dequeued() {
    // Bug: marking on dequeue lets vertex 3 of this diamond enter the queue
    // twice and appear twice in the order.
    let mut diamond = Graph::new(4, true);
    for (u, v) in [(0, 1), (0, 2), (1, 3), (2, 3)] {
        diamond.add_edge(u, v).unwrap();
    }
    assert_eq!(diamond.bfs(0), Ok(vec![0, 1, 2, 3]));
}

#[test]
fn dijkstra_handles_zero_weight_edges() {
    // Bug: treating weight 0 as "no edge" (or using `<=` and looping) gives
    // wrong or missing distances.
    let mut g = Graph::new(4, true);
    for (u, v, w) in [(0, 1, 0), (1, 2, 0), (0, 2, 5), (2, 3, 1)] {
        g.add_weighted_edge(u, v, w).unwrap();
    }
    assert_eq!(g.dijkstra(0), Ok(vec![Some(0), Some(0), Some(0), Some(1)]));
}
