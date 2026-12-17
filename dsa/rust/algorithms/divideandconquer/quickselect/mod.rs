//! # Quickselect
//!
//! The k-th smallest element without sorting everything: partition like
//! quicksort, then continue into the **one** side that contains position
//! k-1. O(n) on average, O(n²) in the worst case.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// `k` is not in `1..=len`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RankOutOfRange {
    /// The rank asked for (1-based).
    pub k: usize,
    /// The number of items.
    pub len: usize,
}

impl fmt::Display for RankOutOfRange {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "k = {} is not in 1..={}", self.k, self.len)
    }
}

impl std::error::Error for RankOutOfRange {}

/// The `k`-th smallest value of `items`, with **k 1-based**: `k = 1` is the
/// minimum, `k = len` the maximum. Duplicates count separately, so the
/// answer always equals `sorted(items)[k - 1]`. Works on a copy.
///
/// Loop on the range `lo..=hi` that must contain position `k - 1`:
///
/// 1. **Lomuto partition** with the last element as pivot: move every value
///    `< pivot` to the front, then put the pivot right after them, at
///    `store`. Everything left of `store` is smaller, everything right is
///    `>=`, so the pivot is in its final sorted position.
/// 2. If `store == k - 1`, done. Otherwise keep only the side containing
///    `k - 1` (a loop, not recursion into both sides as quicksort does).
///
/// Lomuto always places the pivot, so the range shrinks every round even
/// when all values are equal (a Hoare partition that never moves can loop
/// forever there).
///
/// O(n) average time (n + n/2 + n/4 + … ≈ 2n comparisons), O(n²) worst case
/// (already sorted input with a last-element pivot). A random pivot makes
/// the worst case unlikely; *median of medians* makes it O(n) guaranteed.
/// O(n) extra space for the copy.
///
/// # Errors
/// [`RankOutOfRange`] if `k < 1` or `k > items.len()` (so `[]` always fails).
///
/// ```
/// use dsa::algorithms::divideandconquer::quickselect::quickselect;
/// assert_eq!(quickselect(&[3, 2, 1, 5, 6, 4], 2), Ok(2));
/// assert!(quickselect(&[1, 2, 3], 0).is_err());
/// ```
pub fn quickselect(items: &[i64], k: usize) -> Result<i64, RankOutOfRange> {
    if k < 1 || k > items.len() {
        return Err(RankOutOfRange {
            k,
            len: items.len(),
        });
    }
    let mut a = items.to_vec();
    let target = k - 1; // 0-based position in sorted order
    let (mut lo, mut hi) = (0, a.len() - 1);
    loop {
        let store = lomuto_partition(&mut a[lo..=hi]) + lo;
        match store.cmp(&target) {
            std::cmp::Ordering::Equal => return Ok(a[store]),
            // target > store >= lo, so store + 1 <= hi.
            std::cmp::Ordering::Less => lo = store + 1,
            // target < store, so store >= 1 and store - 1 >= lo.
            std::cmp::Ordering::Greater => hi = store - 1,
        }
    }
}

/// Partitions a non-empty slice around its last element and returns the
/// pivot's final index: `a[..p] < a[p] <= a[p+1..]`.
fn lomuto_partition(a: &mut [i64]) -> usize {
    let last = a.len() - 1;
    let pivot = a[last];
    let mut store = 0;
    for i in 0..last {
        if a[i] < pivot {
            a.swap(i, store);
            store += 1;
        }
    }
    a.swap(store, last);
    store
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_example() {
        assert_eq!(quickselect(&[3, 2, 1, 5, 6, 4], 2), Ok(2));
        assert_eq!(quickselect(&[3, 2, 3, 1, 2, 4, 5, 5, 6], 4), Ok(3));
    }

    #[test]
    fn every_rank_equals_sorting() {
        let items = [7, -2, 7, 0, 3, 3, 10, -5, 1];
        let mut sorted = items.to_vec();
        sorted.sort();
        for k in 1..=items.len() {
            assert_eq!(quickselect(&items, k), Ok(sorted[k - 1]), "k = {k}");
        }
    }

    #[test]
    fn all_equal_and_single() {
        assert_eq!(quickselect(&[4; 50], 25), Ok(4));
        assert_eq!(quickselect(&[42], 1), Ok(42));
    }

    #[test]
    fn sorted_input_worst_case_still_correct() {
        let items: Vec<i64> = (0..2000).collect();
        assert_eq!(quickselect(&items, 1), Ok(0));
        assert_eq!(quickselect(&items, 2000), Ok(1999));
    }

    #[test]
    fn k_out_of_range_is_an_error() {
        assert_eq!(
            quickselect(&[1, 2, 3], 0),
            Err(RankOutOfRange { k: 0, len: 3 })
        );
        assert_eq!(
            quickselect(&[1, 2, 3], 4),
            Err(RankOutOfRange { k: 4, len: 3 })
        );
        assert!(quickselect(&[], 1).is_err());
        assert_eq!(
            RankOutOfRange { k: 4, len: 3 }.to_string(),
            "k = 4 is not in 1..=3"
        );
    }

    #[test]
    fn does_not_mutate_input() {
        let items = vec![3, 1, 2];
        let _ = quickselect(&items, 2);
        assert_eq!(items, vec![3, 1, 2]);
    }
}
