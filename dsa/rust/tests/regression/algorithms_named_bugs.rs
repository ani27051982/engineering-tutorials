//! Named regressions for the algorithms: one test per bug that is easy to
//! reintroduce. Each test name states the bug it guards against, and the
//! comment says how the buggy version would fail.
//!
//! Author: Animesh Kumar Dubey

use crate::support::with_small_stack;
use dsa::algorithms::dynamicprogramming::fibonacci::{fibonacci_bottom_up, fibonacci_memo};
use dsa::algorithms::dynamicprogramming::knapsack::knapsack;
use dsa::algorithms::graphtraversal::bfs::bfs;
use dsa::algorithms::searching::binarysearch::binary_search;
use dsa::algorithms::shortestpath::dijkstra::dijkstra;
use dsa::algorithms::sorting::quicksort::quick_sort;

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
    let diamond = [(0, 1), (0, 2), (1, 3), (2, 3)];
    assert_eq!(bfs(4, &diamond, true, 0), Ok(vec![0, 1, 2, 3]));
}

#[test]
fn dijkstra_handles_zero_weight_edges() {
    // Bug: treating weight 0 as "no edge" (or using `<=` and looping) gives
    // wrong or missing distances.
    let edges = [(0, 1, 0), (1, 2, 0), (0, 2, 5), (2, 3, 1)];
    assert_eq!(
        dijkstra(4, &edges, true, 0),
        Ok(vec![Some(0), Some(0), Some(0), Some(1)])
    );
}
