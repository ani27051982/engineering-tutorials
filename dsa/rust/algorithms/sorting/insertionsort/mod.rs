//! # Insertion sort
//!
//! Grow a sorted prefix one element at a time, sliding each new element
//! left past every larger one. O(n²) in general, O(n) on sorted input,
//! O(1) extra space, stable.
//!
//! Author: Animesh Kumar Dubey

use std::cmp::Ordering;

/// Insertion sort: returns a new sorted `Vec`; the input is not modified.
///
/// O(n²) comparisons in general but O(n) on already sorted input, which is
/// why production sorts use it for short runs. Stable.
///
/// ```
/// use dsa::algorithms::sorting::insertionsort::insertion_sort;
/// assert_eq!(insertion_sort(&[3, 1, 2]), vec![1, 2, 3]);
/// ```
pub fn insertion_sort<T: Ord + Clone>(input: &[T]) -> Vec<T> {
    insertion_sort_by(input, T::cmp)
}

/// Insertion sort with a custom comparison, like `slice::sort_by`. Stable:
/// elements that compare `Equal` keep their input order. O(n²), O(n) on
/// sorted input.
///
/// ```
/// use dsa::algorithms::sorting::insertionsort::insertion_sort_by;
/// assert_eq!(insertion_sort_by(&[1, 3, 2], |a, b| b.cmp(a)), vec![3, 2, 1]);
/// ```
pub fn insertion_sort_by<T: Clone>(input: &[T], compare: impl Fn(&T, &T) -> Ordering) -> Vec<T> {
    let mut items = input.to_vec();
    for i in 1..items.len() {
        // Invariant: items[..i] is sorted. Swap the new element leftwards
        // while it is strictly smaller (strict `<` keeps the sort stable).
        let mut j = i;
        while j > 0 && compare(&items[j], &items[j - 1]) == Ordering::Less {
            items.swap(j, j - 1);
            j -= 1;
        }
    }
    items
}

/// Insertion sort by a key, like `slice::sort_by_key`: only keys are
/// compared, so records with equal keys keep their input order. O(n²).
///
/// ```
/// use dsa::algorithms::sorting::insertionsort::insertion_sort_by_key;
/// let records = [(2, "b"), (1, "z"), (2, "a")];
/// assert_eq!(insertion_sort_by_key(&records, |r| r.0), vec![(1, "z"), (2, "b"), (2, "a")]);
/// ```
pub fn insertion_sort_by_key<T: Clone, K: Ord>(input: &[T], key: impl Fn(&T) -> K) -> Vec<T> {
    insertion_sort_by(input, |a, b| key(a).cmp(&key(b)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::{check_sorts_i64, stability_case};

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("insertion_sort", insertion_sort);
    }

    #[test]
    fn is_stable() {
        let (input, expected) = stability_case();
        assert_eq!(insertion_sort(&input), expected);
    }

    #[test]
    fn sorts_strings() {
        assert_eq!(insertion_sort(&["b", "c", "a"]), vec!["a", "b", "c"]);
    }

    #[test]
    fn by_key_compares_keys_only() {
        let records = [(1, 'd'), (0, 'c'), (1, 'b'), (0, 'a')];
        assert_eq!(
            insertion_sort_by_key(&records, |r| r.0),
            vec![(0, 'c'), (0, 'a'), (1, 'd'), (1, 'b')]
        );
        assert_eq!(
            insertion_sort_by(&[2, 9, 4], |a, b| b.cmp(a)),
            vec![9, 4, 2]
        );
    }
}
