//! # Ternary search
//!
//! Find the maximum of a **strictly unimodal** sequence (strictly
//! increasing, then strictly decreasing) by comparing two probes that split
//! the range into thirds and discarding the third that cannot hold the
//! peak. O(log n) comparisons, O(1) extra space. The same idea finds the
//! extremum of a unimodal *function* over real numbers.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;

/// Index of the maximum of a strictly unimodal slice.
///
/// Precondition: `items` strictly increases, then strictly decreases;
/// either part may be empty, so a strictly monotone slice qualifies.
///
/// While the range `[lo, hi]` has more than 3 elements, probe
/// `m1 = lo + (hi - lo) / 3` and `m2 = hi - (hi - lo) / 3`:
/// * `items[m1] < items[m2]`: `m1` is on the rising side, so the peak is
///   after it: `lo = m1 + 1`.
/// * otherwise the peak is before `m2`: `hi = m2 - 1`. (Equal probes can
///   only happen with the peak strictly between them, so this is safe.)
///
/// Then scan the last few elements and return the first index of the
/// largest. Plateaus break the precondition: the result is still
/// deterministic but may not be the maximum (`[0,0,0,0,0,0,0,9,0]` gives 0).
///
/// O(log n) comparisons (each step keeps two thirds; log base 3/2), O(1)
/// extra space. On an array, a binary search on `items[i] < items[i + 1]`
/// needs fewer comparisons; ternary search is the classic teaching version.
///
/// # Errors
/// [`DsaError::Empty`] for an empty slice (it has no maximum).
///
/// ```
/// use dsa::algorithms::searching::ternarysearch::ternary_search;
/// assert_eq!(ternary_search(&[1, 3, 5, 7, 6, 2])?, 3);
/// assert!(ternary_search::<i32>(&[]).is_err());
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn ternary_search<T: Ord>(items: &[T]) -> Result<usize, DsaError> {
    if items.is_empty() {
        return Err(DsaError::Empty);
    }
    let (mut lo, mut hi) = (0, items.len() - 1);
    // Invariant: the peak is in [lo, hi].
    while hi - lo > 2 {
        let m1 = lo + (hi - lo) / 3;
        let m2 = hi - (hi - lo) / 3;
        if items[m1] < items[m2] {
            lo = m1 + 1;
        } else {
            hi = m2 - 1;
        }
    }
    let mut best = lo;
    for i in lo + 1..=hi {
        if items[i] > items[best] {
            best = i; // strict: the first index of the largest value wins
        }
    }
    Ok(best)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_the_peak_at_every_position() {
        for n in 1..30usize {
            for peak in 0..n {
                let items: Vec<i64> = (0..n)
                    .map(|i| -((i as i64) - (peak as i64)).abs())
                    .collect();
                assert_eq!(ternary_search(&items), Ok(peak), "n = {n}, peak = {peak}");
            }
        }
    }

    #[test]
    fn monotone_slices() {
        assert_eq!(ternary_search(&[1, 2, 3, 4, 5]), Ok(4));
        assert_eq!(ternary_search(&[5, 4, 3, 2, 1]), Ok(0));
        assert_eq!(ternary_search(&[9]), Ok(0));
        assert_eq!(ternary_search(&[1, 2]), Ok(1));
        assert_eq!(ternary_search(&[2, 1]), Ok(0));
    }

    #[test]
    fn plateau_breaks_the_precondition_deterministically() {
        // Documented behaviour, not a feature: probes 2 and 6 compare equal
        // and the peak at 7 is discarded.
        assert_eq!(ternary_search(&[0, 0, 0, 0, 0, 0, 0, 9, 0]), Ok(0));
    }

    #[test]
    fn empty_is_an_error() {
        assert_eq!(ternary_search::<u8>(&[]), Err(DsaError::Empty));
    }
}
