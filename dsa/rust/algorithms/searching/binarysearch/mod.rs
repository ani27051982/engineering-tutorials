//! # Binary search
//!
//! On sorted input, compare with the middle element and discard half of the
//! remaining range each step: O(log n). This module holds three variants
//! built on the same half-open interval `[lo, hi)`:
//!
//! * [`lower_bound`]: first index with `items[i] >= target`.
//! * [`binary_search`]: the **leftmost** index equal to `target`.
//! * [`search_rotated`]: search a rotated sorted slice of distinct values.
//!
//! Author: Animesh Kumar Dubey

/// First index `i` with `items[i] >= target`, or `items.len()` if there is
/// none. This is also where `target` would be inserted to keep the slice
/// sorted. `items` must be sorted ascending. O(log n).
///
/// ```
/// use dsa::algorithms::searching::binarysearch::lower_bound;
/// assert_eq!(lower_bound(&[1, 3, 3, 5], &3), 1);
/// assert_eq!(lower_bound(&[1, 3, 3, 5], &4), 3);
/// assert_eq!(lower_bound(&[1, 3, 3, 5], &9), 4);
/// ```
pub fn lower_bound<T: Ord>(items: &[T], target: &T) -> usize {
    let (mut lo, mut hi) = (0, items.len());
    // Invariant: everything before lo is < target; everything from hi on is >= target.
    while lo < hi {
        // `lo + (hi - lo) / 2` cannot overflow, unlike `(lo + hi) / 2`.
        let mid = lo + (hi - lo) / 2;
        if items[mid] < *target {
            lo = mid + 1;
        } else {
            hi = mid;
        }
    }
    lo
}

/// Index of the **leftmost** element equal to `target` in a sorted slice,
/// or `None` (the fixtures write that as `-1`). Built on [`lower_bound`],
/// so duplicates return their first position (the standard library's
/// `binary_search` may return any of them). O(log n).
///
/// ```
/// use dsa::algorithms::searching::binarysearch::binary_search;
/// assert_eq!(binary_search(&[1, 2, 2, 2, 3], &2), Some(1));
/// assert_eq!(binary_search(&[1, 3, 5], &4), None);
/// ```
pub fn binary_search<T: Ord>(items: &[T], target: &T) -> Option<usize> {
    let index = lower_bound(items, target);
    (index < items.len() && items[index] == *target).then_some(index)
}

/// Finds `target` in a sorted slice of **distinct** values that has been
/// rotated (for example `[4, 5, 6, 1, 2, 3]`). O(log n).
///
/// At every step at least one half of `[lo, hi)` is in order; check whether
/// the target falls inside that ordered half and discard the other one.
///
/// ```
/// use dsa::algorithms::searching::binarysearch::search_rotated;
/// assert_eq!(search_rotated(&[4, 5, 6, 7, 0, 1, 2], &0), Some(4));
/// assert_eq!(search_rotated(&[4, 5, 6, 7, 0, 1, 2], &3), None);
/// ```
pub fn search_rotated<T: Ord>(items: &[T], target: &T) -> Option<usize> {
    let (mut lo, mut hi) = (0, items.len());
    while lo < hi {
        let mid = lo + (hi - lo) / 2;
        if items[mid] == *target {
            return Some(mid);
        }
        if items[lo] <= items[mid] {
            // Left part [lo, mid] is sorted.
            if items[lo] <= *target && *target < items[mid] {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        } else if items[mid] < *target && *target <= items[hi - 1] {
            // Right part [mid, hi) is sorted and holds the target.
            lo = mid + 1;
        } else {
            hi = mid;
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lower_bound_edges() {
        let a = [1, 3, 5, 7, 9];
        assert_eq!(lower_bound(&a, &-10), 0);
        assert_eq!(lower_bound(&a, &1), 0);
        assert_eq!(lower_bound(&a, &6), 3);
        assert_eq!(lower_bound(&a, &9), 4);
        assert_eq!(lower_bound(&a, &10), 5);
        assert_eq!(lower_bound::<i32>(&[], &3), 0);
    }

    #[test]
    fn binary_search_returns_leftmost_duplicate() {
        assert_eq!(binary_search(&[2, 2, 2, 2], &2), Some(0));
        assert_eq!(binary_search(&[-9, -4, -4, 0, 8], &-4), Some(1));
        assert_eq!(binary_search(&[1, 3, 5], &0), None);
        assert_eq!(binary_search(&[1, 3, 5], &6), None);
        assert_eq!(binary_search::<i32>(&[], &6), None);
    }

    #[test]
    fn rotated_search_finds_every_element_at_every_rotation() {
        let base: Vec<i32> = (0..9).map(|x| x * 3).collect();
        for shift in 0..base.len() {
            let mut rotated = base.clone();
            rotated.rotate_left(shift);
            for (i, x) in rotated.iter().enumerate() {
                assert_eq!(search_rotated(&rotated, x), Some(i), "{rotated:?} {x}");
            }
            assert_eq!(search_rotated(&rotated, &1), None);
        }
        assert_eq!(search_rotated::<i32>(&[], &1), None);
    }
}
