//! # Maximum sum subarray of size k
//!
//! The largest sum of `k` consecutive elements. Recomputing every window is
//! O(n·k); sliding the window adds the element that enters and subtracts
//! the one that leaves, so each step is O(1) and the whole scan O(n).
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// `k` is not a valid window size for the input.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct InvalidWindow {
    /// The window size asked for.
    pub k: usize,
    /// The number of elements.
    pub len: usize,
}

impl fmt::Display for InvalidWindow {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "window size {} is not in 1..={}", self.k, self.len)
    }
}

impl std::error::Error for InvalidWindow {}

/// The largest sum over all windows of exactly `k` consecutive elements of
/// `nums`. Negative numbers are allowed.
///
/// 1. Sum the first window `nums[0..k]`; it is also the best so far (starting
///    the best at 0 would be wrong when every sum is negative).
/// 2. For each `right` in `k..n`: `sum += nums[right] - nums[right - k]`
///    (one element enters, one leaves) and keep the maximum. The loop runs
///    up to and including the last window `nums[n-k..n]`.
///
/// The sum is kept in `i128`, so no `i64` input can overflow.
///
/// O(n) time, O(1) extra space.
///
/// # Errors
/// [`InvalidWindow`] if `k < 1` or `k > nums.len()` (so `[]` always fails).
///
/// ```
/// use dsa::algorithms::slidingwindow::maxsumsubarray::max_sum_subarray;
/// assert_eq!(max_sum_subarray(&[2, 1, 5, 1, 3, 2], 3), Ok(9));
/// ```
pub fn max_sum_subarray(nums: &[i64], k: usize) -> Result<i128, InvalidWindow> {
    if k < 1 || k > nums.len() {
        return Err(InvalidWindow { k, len: nums.len() });
    }
    let mut sum: i128 = nums[..k].iter().map(|&x| i128::from(x)).sum();
    let mut best = sum;
    for right in k..nums.len() {
        sum += i128::from(nums[right]) - i128::from(nums[right - k]);
        best = best.max(sum);
    }
    Ok(best)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_example() {
        assert_eq!(max_sum_subarray(&[2, 1, 5, 1, 3, 2], 3), Ok(9));
    }

    #[test]
    fn all_negative() {
        assert_eq!(max_sum_subarray(&[-8, -7, -9, -10], 1), Ok(-7));
        assert_eq!(max_sum_subarray(&[-3, -4, -5], 2), Ok(-7));
    }

    #[test]
    fn best_window_is_the_last_one() {
        assert_eq!(max_sum_subarray(&[1, 1, 1, 9, 9], 2), Ok(18));
    }

    #[test]
    fn window_covers_everything() {
        assert_eq!(max_sum_subarray(&[4, -1, 2], 3), Ok(5));
    }

    #[test]
    fn huge_values_do_not_overflow() {
        assert_eq!(
            max_sum_subarray(&[i64::MAX, i64::MAX], 2),
            Ok(2 * i128::from(i64::MAX))
        );
    }

    #[test]
    fn invalid_window_sizes() {
        assert_eq!(
            max_sum_subarray(&[1, 2], 0),
            Err(InvalidWindow { k: 0, len: 2 })
        );
        assert_eq!(
            max_sum_subarray(&[1, 2], 3),
            Err(InvalidWindow { k: 3, len: 2 })
        );
        assert!(max_sum_subarray(&[], 1).is_err());
        assert_eq!(
            InvalidWindow { k: 3, len: 2 }.to_string(),
            "window size 3 is not in 1..=2"
        );
    }
}
