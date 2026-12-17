//! # Selection sort
//!
//! Repeatedly find the smallest element of the unsorted suffix and swap it
//! to the front of that suffix. Always O(n²) comparisons but at most n − 1
//! swaps, O(1) extra space, not stable.
//!
//! Author: Animesh Kumar Dubey

/// Selection sort: returns a new sorted `Vec`; the input is not modified.
///
/// Always O(n²) comparisons (even on sorted input: it never knows the
/// suffix is sorted until it has scanned it) but at most `n - 1` swaps,
/// which is its one selling point when writes are expensive. Not stable:
/// the long-distance swap can jump an element over an equal one.
///
/// ```
/// use dsa::algorithms::sorting::selectionsort::selection_sort;
/// assert_eq!(selection_sort(&[3, -1, 2, -1]), vec![-1, -1, 2, 3]);
/// ```
pub fn selection_sort<T: Ord + Clone>(input: &[T]) -> Vec<T> {
    let mut items = input.to_vec();
    let n = items.len();
    for start in 0..n.saturating_sub(1) {
        // Invariant: items[..start] holds the `start` smallest elements in
        // order; find the minimum of items[start..] (first one on ties).
        let mut smallest = start;
        for i in start + 1..n {
            if items[i] < items[smallest] {
                smallest = i;
            }
        }
        items.swap(start, smallest);
    }
    items
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::{check_sorts_i64, Tagged};

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("selection_sort", selection_sort);
    }

    #[test]
    fn is_not_stable() {
        // The first 2 is swapped behind the second one when 1 moves to the
        // front: equal keys change order, which is allowed for this sort.
        let input = [Tagged(2, 'a'), Tagged(2, 'b'), Tagged(1, 'c')];
        assert_eq!(
            selection_sort(&input),
            vec![Tagged(1, 'c'), Tagged(2, 'b'), Tagged(2, 'a')]
        );
    }

    #[test]
    fn sorts_strings_and_large_values() {
        assert_eq!(selection_sort(&["c", "a", "b"]), vec!["a", "b", "c"]);
        assert_eq!(
            selection_sort(&[i64::MAX, i64::MIN, 0]),
            vec![i64::MIN, 0, i64::MAX]
        );
    }
}
