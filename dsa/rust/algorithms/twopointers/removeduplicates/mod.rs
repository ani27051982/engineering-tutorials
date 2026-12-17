//! # Remove duplicates from a sorted array
//!
//! A "write" pointer trails a "read" pointer and keeps a value only when it
//! differs from the last value kept. O(n) time.
//!
//! Author: Animesh Kumar Dubey

/// A new `Vec` with consecutive duplicates collapsed: for sorted input that
/// means each distinct value once, in order. The input is not modified.
///
/// The output's end is the write pointer; the loop is the read pointer. A
/// value is kept only when it differs from the last value kept. O(n) time,
/// O(n) space for the result.
///
/// ```
/// use dsa::algorithms::twopointers::removeduplicates::remove_duplicates;
/// assert_eq!(remove_duplicates(&[0, 0, 1, 1, 1, 2]), vec![0, 1, 2]);
/// ```
pub fn remove_duplicates<T: PartialEq + Clone>(sorted: &[T]) -> Vec<T> {
    let mut out: Vec<T> = Vec::with_capacity(sorted.len());
    for item in sorted {
        if out.last() != Some(item) {
            out.push(item.clone());
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn edge_cases() {
        assert_eq!(remove_duplicates::<i32>(&[]), Vec::<i32>::new());
        assert_eq!(remove_duplicates(&[5]), vec![5]);
        assert_eq!(remove_duplicates(&[-1, -1, -1]), vec![-1]);
    }

    #[test]
    fn input_is_untouched() {
        let input = vec![1, 1, 2];
        assert_eq!(remove_duplicates(&input), vec![1, 2]);
        assert_eq!(input, vec![1, 1, 2]);
    }

    #[test]
    fn only_collapses_adjacent_duplicates() {
        // Unsorted input keeps non-adjacent repeats: sort first.
        assert_eq!(remove_duplicates(&[1, 2, 1]), vec![1, 2, 1]);
    }
}
