//! # Linear search
//!
//! Check every element from left to right. Works on any slice, sorted or
//! not. O(n) time, O(1) space.
//!
//! Author: Animesh Kumar Dubey

/// Index of the first element equal to `target`, scanning left to right,
/// or `None` (the fixtures write that as `-1`). O(n).
///
/// ```
/// use dsa::algorithms::searching::linearsearch::linear_search;
/// assert_eq!(linear_search(&[4, 2, 4], &4), Some(0));
/// assert_eq!(linear_search(&[4, 2, 4], &9), None);
/// ```
pub fn linear_search<T: PartialEq>(items: &[T], target: &T) -> Option<usize> {
    items.iter().position(|item| item == target)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_first_match_in_unsorted_data() {
        assert_eq!(linear_search(&[9, 3, 7], &7), Some(2));
        assert_eq!(linear_search(&[5, 1, 5], &5), Some(0));
    }

    #[test]
    fn reports_absent_values() {
        assert_eq!(linear_search::<i32>(&[], &7), None);
        assert_eq!(linear_search(&["a", "b"], &"c"), None);
    }
}
