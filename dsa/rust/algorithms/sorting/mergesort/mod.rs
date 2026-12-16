//! # Merge sort
//!
//! Split in half, sort each half recursively, merge the two sorted halves.
//! Always O(n log n), O(n) extra space, stable.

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
    if input.len() <= 1 {
        return input.to_vec();
    }
    let (left, right) = input.split_at(input.len() / 2);
    merge(&merge_sort(left), &merge_sort(right))
}

/// Merges two sorted slices into one sorted `Vec`. O(a + b).
fn merge<T: Ord + Clone>(left: &[T], right: &[T]) -> Vec<T> {
    let mut out = Vec::with_capacity(left.len() + right.len());
    let (mut i, mut j) = (0, 0);
    while i < left.len() && j < right.len() {
        // `<=` (not `<`) prefers the left element on ties: that is stability.
        if left[i] <= right[j] {
            out.push(left[i].clone());
            i += 1;
        } else {
            out.push(right[j].clone());
            j += 1;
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
        assert_eq!(merge(&[1, 3, 3], &[2, 3]), vec![1, 2, 3, 3, 3]);
        assert_eq!(merge::<i32>(&[], &[1]), vec![1]);
    }

    #[test]
    fn sorts_strings() {
        let words = ["pear", "apple", "fig"];
        assert_eq!(merge_sort(&words), vec!["apple", "fig", "pear"]);
    }
}
