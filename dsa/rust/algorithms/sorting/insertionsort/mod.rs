//! # Insertion sort
//!
//! Grow a sorted prefix one element at a time, sliding each new element
//! left past every larger one. O(n²) in general, O(n) on sorted input,
//! O(1) extra space, stable.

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
    let mut items = input.to_vec();
    for i in 1..items.len() {
        // Invariant: items[..i] is sorted. Swap the new element leftwards
        // while it is strictly smaller (strict `<` keeps the sort stable).
        let mut j = i;
        while j > 0 && items[j] < items[j - 1] {
            items.swap(j, j - 1);
            j -= 1;
        }
    }
    items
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
}
