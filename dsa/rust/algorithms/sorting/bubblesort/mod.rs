//! # Bubble sort
//!
//! Sweep the slice again and again, swapping every adjacent pair that is
//! out of order. After pass `p` the largest `p` elements sit in their final
//! places at the end, like bubbles rising. Stop as soon as a pass swaps
//! nothing. O(n²) in general, O(n) on sorted input, O(1) extra space,
//! stable.
//!
//! Author: Animesh Kumar Dubey

use std::cmp::Ordering;

/// Bubble sort: returns a new sorted `Vec`; the input is not modified.
///
/// O(n²) comparisons and swaps in the worst and average case. The early
/// exit (stop after a pass without a swap) makes already sorted input
/// O(n): one pass, no swaps. Stable, because only strictly out-of-order
/// neighbours are swapped.
///
/// ```
/// use dsa::algorithms::sorting::bubblesort::bubble_sort;
/// assert_eq!(bubble_sort(&[3, 1, 2, 1]), vec![1, 1, 2, 3]);
/// ```
pub fn bubble_sort<T: Ord + Clone>(input: &[T]) -> Vec<T> {
    bubble_sort_by(input, T::cmp)
}

/// Bubble sort with a custom comparison, like `slice::sort_by`. Stable:
/// elements that compare `Equal` keep their input order. O(n²), O(n) on
/// sorted input.
///
/// ```
/// use dsa::algorithms::sorting::bubblesort::bubble_sort_by;
/// // Descending order.
/// assert_eq!(bubble_sort_by(&[1, 3, 2], |a, b| b.cmp(a)), vec![3, 2, 1]);
/// ```
pub fn bubble_sort_by<T: Clone>(input: &[T], compare: impl Fn(&T, &T) -> Ordering) -> Vec<T> {
    sort_counting_passes(input, compare).0
}

/// Bubble sort by a key, like `slice::sort_by_key`: only the keys are
/// compared, so records with equal keys keep their input order (stable).
/// O(n²) key comparisons, O(n) on sorted input.
///
/// ```
/// use dsa::algorithms::sorting::bubblesort::bubble_sort_by_key;
/// let records = [(2, "b"), (1, "z"), (2, "a")];
/// assert_eq!(bubble_sort_by_key(&records, |r| r.0), vec![(1, "z"), (2, "b"), (2, "a")]);
/// ```
pub fn bubble_sort_by_key<T: Clone, K: Ord>(input: &[T], key: impl Fn(&T) -> K) -> Vec<T> {
    bubble_sort_by(input, |a, b| key(a).cmp(&key(b)))
}

/// The algorithm itself; also returns how many passes it made, so the unit
/// tests can prove the early exit (sorted input = exactly one pass).
fn sort_counting_passes<T: Clone>(
    input: &[T],
    compare: impl Fn(&T, &T) -> Ordering,
) -> (Vec<T>, usize) {
    let mut items = input.to_vec();
    let mut passes = 0;
    // Invariant: items[end..] holds the largest elements in final order, so
    // each pass only needs to look at items[..end].
    let mut end = items.len();
    while end > 1 {
        passes += 1;
        let mut swapped = false;
        for i in 0..end - 1 {
            // Strictly greater only: swapping equal neighbours would break
            // stability.
            if compare(&items[i + 1], &items[i]) == Ordering::Less {
                items.swap(i, i + 1);
                swapped = true;
            }
        }
        if !swapped {
            break; // Nothing moved, so everything is in order.
        }
        end -= 1;
    }
    (items, passes)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::{check_sorts_i64, stability_case};

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("bubble_sort", bubble_sort);
    }

    #[test]
    fn is_stable() {
        let (input, expected) = stability_case();
        assert_eq!(bubble_sort(&input), expected);
        let records = [(1, 'd'), (0, 'c'), (1, 'b'), (0, 'a')];
        assert_eq!(
            bubble_sort_by_key(&records, |r| r.0),
            vec![(0, 'c'), (0, 'a'), (1, 'd'), (1, 'b')]
        );
    }

    #[test]
    fn sorted_input_takes_exactly_one_pass() {
        // Bug guarded: without the early exit this would be n - 1 passes.
        let sorted: Vec<i32> = (0..100).collect();
        let (out, passes) = sort_counting_passes(&sorted, i32::cmp);
        assert_eq!(out, sorted);
        assert_eq!(passes, 1);
    }

    #[test]
    fn reversed_input_takes_n_minus_one_passes() {
        let reversed: Vec<i32> = (0..10).rev().collect();
        let (out, passes) = sort_counting_passes(&reversed, i32::cmp);
        assert_eq!(out, (0..10).collect::<Vec<_>>());
        assert_eq!(passes, 9);
        assert_eq!(sort_counting_passes::<i32>(&[], i32::cmp).1, 0);
    }

    #[test]
    fn custom_comparison_and_strings() {
        assert_eq!(bubble_sort_by(&[2, 9, 4], |a, b| b.cmp(a)), vec![9, 4, 2]);
        assert_eq!(bubble_sort(&["pear", "fig"]), vec!["fig", "pear"]);
    }
}
