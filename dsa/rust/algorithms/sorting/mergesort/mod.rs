//! # Merge sort
//!
//! Split in half, sort each half recursively, merge the two sorted halves.
//! Always O(n log n), O(n) extra space, stable.
//!
//! Author: Animesh Kumar Dubey

use std::cmp::Ordering;

/// Merge sort: returns a new sorted `Vec`; the input is not modified.
///
/// Always O(n log n): the recursion has log n levels and each level merges
/// n elements. Needs O(n) extra space for merging. Stable, because on ties
/// the merge takes from the left half first.
///
/// ```
/// use dsa::algorithms::sorting::mergesort::merge_sort;
/// assert_eq!(merge_sort(&[5, -1, 5, 0]), vec![-1, 0, 5, 5]);
/// ```
pub fn merge_sort<T: Ord + Clone>(input: &[T]) -> Vec<T> {
    merge_sort_by(input, T::cmp)
}

/// Merge sort with a custom comparison, like `slice::sort_by`. Stable: on
/// ties the merge takes the left element. O(n log n), O(n) extra space.
///
/// ```
/// use dsa::algorithms::sorting::mergesort::merge_sort_by;
/// assert_eq!(merge_sort_by(&[1, 3, 2], |a, b| b.cmp(a)), vec![3, 2, 1]);
/// ```
pub fn merge_sort_by<T: Clone>(input: &[T], compare: impl Fn(&T, &T) -> Ordering) -> Vec<T> {
    sort_recursive(input, &compare)
}

/// The recursion behind [`merge_sort_by`]. It borrows the comparison
/// (`&F`) so every level shares one closure.
fn sort_recursive<T: Clone, F: Fn(&T, &T) -> Ordering>(input: &[T], compare: &F) -> Vec<T> {
    if input.len() <= 1 {
        return input.to_vec();
    }
    // Left half = first n / 2 elements, as in every language of the repo.
    let (left, right) = input.split_at(input.len() / 2);
    merge(
        &sort_recursive(left, compare),
        &sort_recursive(right, compare),
        compare,
    )
}

/// Merge sort by a key, like `slice::sort_by_key`: only keys are compared,
/// so records with equal keys keep their input order. O(n log n).
///
/// ```
/// use dsa::algorithms::sorting::mergesort::merge_sort_by_key;
/// let records = [(2, "b"), (1, "z"), (2, "a")];
/// assert_eq!(merge_sort_by_key(&records, |r| r.0), vec![(1, "z"), (2, "b"), (2, "a")]);
/// ```
pub fn merge_sort_by_key<T: Clone, K: Ord>(input: &[T], key: impl Fn(&T) -> K) -> Vec<T> {
    merge_sort_by(input, |a, b| key(a).cmp(&key(b)))
}

/// Merges two sorted slices into one sorted `Vec`. O(a + b).
fn merge<T: Clone>(left: &[T], right: &[T], compare: &impl Fn(&T, &T) -> Ordering) -> Vec<T> {
    let mut out = Vec::with_capacity(left.len() + right.len());
    let (mut i, mut j) = (0, 0);
    while i < left.len() && j < right.len() {
        // Take the right element only if it is strictly smaller: on ties the
        // left one goes first, and that is stability.
        if compare(&right[j], &left[i]) == Ordering::Less {
            out.push(right[j].clone());
            j += 1;
        } else {
            out.push(left[i].clone());
            i += 1;
        }
    }
    out.extend_from_slice(&left[i..]);
    out.extend_from_slice(&right[j..]);
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::{check_sorts_i64, stability_case};

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("merge_sort", merge_sort);
    }

    #[test]
    fn is_stable() {
        let (input, expected) = stability_case();
        assert_eq!(merge_sort(&input), expected);
    }

    #[test]
    fn merge_keeps_left_element_first_on_ties() {
        assert_eq!(merge(&[1, 3, 3], &[2, 3], &i32::cmp), vec![1, 2, 3, 3, 3]);
        assert_eq!(merge::<i32>(&[], &[1], &i32::cmp), vec![1]);
        let by_key = |a: &(i32, char), b: &(i32, char)| a.0.cmp(&b.0);
        assert_eq!(
            merge(&[(1, 'z')], &[(1, 'a')], &by_key),
            vec![(1, 'z'), (1, 'a')]
        );
    }

    #[test]
    fn sorts_strings() {
        let words = ["pear", "apple", "fig"];
        assert_eq!(merge_sort(&words), vec!["apple", "fig", "pear"]);
    }

    #[test]
    fn by_key_compares_keys_only() {
        let records = [(1, 'd'), (0, 'c'), (1, 'b'), (0, 'a')];
        assert_eq!(
            merge_sort_by_key(&records, |r| r.0),
            vec![(0, 'c'), (0, 'a'), (1, 'd'), (1, 'b')]
        );
    }
}
