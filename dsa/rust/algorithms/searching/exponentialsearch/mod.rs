//! # Exponential search
//!
//! Double a bound (1, 2, 4, 8, ...) until it passes the target, then binary
//! search between the last two bounds. O(log i) where `i` is the position
//! of the answer, which beats plain binary search when the answer is near
//! the front, and works on lists whose length is unknown or unbounded.
//! Returns the **leftmost** match.
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::searching::binarysearch::lower_bound;

/// Leftmost index of `target` in the ascending slice `items`, or `None`
/// (the fixtures write that as `-1`).
///
/// 1. `bound = 1`; while `bound < n` and `items[bound] < target`, double it.
///    Afterwards the leftmost copy of the target (if any) is in
///    `[bound / 2, min(bound, n - 1)]`: everything before `bound / 2` was
///    smaller, and `items[bound]` (if it exists) is not.
/// 2. Run [`lower_bound`] on that window and check the element found.
///
/// Index 0 is covered by the first window `[0, 1]`, and the last index by
/// clamping the window end to `n - 1`.
///
/// O(log i) comparisons, `i` = position of the answer; O(1) extra space.
///
/// ```
/// use dsa::algorithms::searching::exponentialsearch::exponential_search;
/// let items: Vec<i32> = (0..17).collect();
/// assert_eq!(exponential_search(&items, &16), Some(16));
/// assert_eq!(exponential_search(&items, &0), Some(0));
/// assert_eq!(exponential_search(&items, &17), None);
/// ```
pub fn exponential_search<T: Ord>(items: &[T], target: &T) -> Option<usize> {
    let n = items.len();
    if n == 0 {
        return None;
    }
    let mut bound = 1;
    while bound < n && items[bound] < *target {
        bound *= 2;
    }
    let lo = bound / 2;
    let hi = bound.min(n - 1) + 1; // half-open window [lo, hi)
    let index = lo + lower_bound(&items[lo..hi], target);
    (index < hi && items[index] == *target).then_some(index)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_first_last_and_every_element() {
        for n in 1..40 {
            let items: Vec<i32> = (0..n).map(|x| 3 * x).collect();
            for (i, x) in items.iter().enumerate() {
                assert_eq!(exponential_search(&items, x), Some(i), "n = {n}");
                assert_eq!(exponential_search(&items, &(x + 1)), None);
            }
        }
    }

    #[test]
    fn returns_the_leftmost_duplicate_across_windows() {
        // The run of 2s starts in window [1, 2] and continues into [2, 4].
        assert_eq!(exponential_search(&[1, 2, 2, 2, 2, 3], &2), Some(1));
        assert_eq!(exponential_search(&[2, 2, 2, 2], &2), Some(0));
    }

    #[test]
    fn empty_and_out_of_range() {
        assert_eq!(exponential_search::<i32>(&[], &1), None);
        assert_eq!(exponential_search(&[1, 3, 5], &-1), None);
        assert_eq!(exponential_search(&[1, 3, 5], &9), None);
    }
}
