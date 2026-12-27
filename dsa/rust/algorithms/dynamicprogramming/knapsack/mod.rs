//! # 0/1 knapsack
//!
//! Choose a subset of items, each with a weight and a value, to maximise the
//! total value without exceeding a capacity; each item is used at most once.
//! One DP row over capacities: O(items × capacity) time, O(capacity) space.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;

/// 0/1 knapsack: the largest total value of items whose weights fit in
/// `capacity`, each item used at most once.
///
/// One row `best[c]` = best value with capacity `c` using the items seen so
/// far. Capacities are updated from high to low so that each item is
/// counted at most once (low to high would allow reusing it: that is the
/// *unbounded* knapsack). O(items × capacity) time, O(capacity) space.
///
/// # Errors
/// [`DsaError::LengthMismatch`] if `weights` and `values` differ in length;
/// [`DsaError::Overflow`] if the best total does not fit in a `u64`.
///
/// ```
/// use dsa::algorithms::dynamicprogramming::knapsack::knapsack;
/// assert_eq!(knapsack(&[1, 3, 4, 5], &[1, 4, 5, 7], 7), Ok(9));
/// ```
pub fn knapsack(weights: &[usize], values: &[u64], capacity: usize) -> Result<u64, DsaError> {
    if weights.len() != values.len() {
        return Err(DsaError::LengthMismatch {
            left: weights.len(),
            right: values.len(),
        });
    }
    let mut best = vec![0u64; capacity + 1];
    for (&weight, &value) in weights.iter().zip(values) {
        // Descending, so best[c - weight] still excludes this item.
        for c in (weight..=capacity).rev() {
            let with_item = best[c - weight]
                .checked_add(value)
                .ok_or(DsaError::Overflow)?;
            best[c] = best[c].max(with_item);
        }
    }
    Ok(best[capacity])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_cases() {
        assert_eq!(knapsack(&[10, 20, 30], &[60, 100, 120], 50), Ok(220));
        assert_eq!(knapsack(&[2, 2, 2], &[3, 3, 3], 6), Ok(9));
    }

    #[test]
    fn edge_cases() {
        assert_eq!(knapsack(&[5], &[10], 4), Ok(0));
        assert_eq!(knapsack(&[], &[], 10), Ok(0));
        assert_eq!(
            knapsack(&[0], &[5], 0),
            Ok(5),
            "a weightless item always fits"
        );
    }

    #[test]
    fn totals_above_32_bits_are_exact() {
        assert_eq!(
            knapsack(&[1, 1], &[2_000_000_000, 2_000_000_000], 2),
            Ok(4_000_000_000)
        );
    }

    #[test]
    fn a_total_above_u64_is_an_error_in_every_build_profile() {
        // With a plain `+` this panics in a debug build and wraps to Ok(u64::MAX) in a release
        // build: the wrapped total 0 loses the maximum against one item alone.
        assert_eq!(
            knapsack(&[1, 1], &[u64::MAX, 1], 2),
            Err(DsaError::Overflow)
        );
        // Only one of the two items fits, so nothing overflows.
        assert_eq!(knapsack(&[1, 1], &[u64::MAX, 1], 1), Ok(u64::MAX));
    }

    #[test]
    fn mismatched_lengths_are_an_error() {
        assert_eq!(
            knapsack(&[1, 2], &[1], 5),
            Err(DsaError::LengthMismatch { left: 2, right: 1 })
        );
    }

    #[test]
    fn uses_each_item_once() {
        // Unbounded knapsack would take the single item three times (value 30).
        assert_eq!(knapsack(&[1], &[10], 3), Ok(10));
    }
}
