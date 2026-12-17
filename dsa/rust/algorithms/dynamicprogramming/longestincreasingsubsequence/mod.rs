//! # Longest increasing subsequence (LIS)
//!
//! A *subsequence* keeps some elements in their original order (they need
//! not be adjacent). The LIS is the longest one whose values are **strictly**
//! increasing. Two functions:
//!
//! * [`lis_length`]: the length, by patience sorting in O(n log n).
//! * [`lis_sequence`]: one canonical LIS (the one whose index list is
//!   lexicographically smallest), by an O(n²) DP that runs right to left.
//!
//! Author: Animesh Kumar Dubey

/// Length of the longest strictly increasing subsequence of `nums`.
///
/// **Patience sorting.** `tails[len - 1]` holds the smallest value that can
/// end an increasing subsequence of length `len` seen so far. `tails` is
/// always strictly increasing, so for each `x` a binary search finds the
/// first tail `>= x` (a *lower bound*): replacing it with `x` keeps every
/// length achievable with a smaller ending value, and if no tail is `>= x`,
/// `x` extends the longest subsequence. The answer is `tails.len()`.
///
/// Lower bound (not upper bound) is what makes the subsequence *strictly*
/// increasing: an equal value replaces its twin instead of extending it.
///
/// The textbook O(n²) DP (`len[i] = 1 + max len[j]` over `j < i` with
/// `nums[j] < nums[i]`) gives the same number; see [`lis_sequence`] for its
/// mirror image.
///
/// O(n log n) time, O(n) extra space.
///
/// ```
/// use dsa::algorithms::dynamicprogramming::longestincreasingsubsequence::lis_length;
/// assert_eq!(lis_length(&[10, 9, 2, 5, 3, 7, 101, 18]), 4);
/// assert_eq!(lis_length(&[7, 7, 7, 7]), 1);
/// ```
pub fn lis_length(nums: &[i64]) -> usize {
    let mut tails: Vec<i64> = Vec::with_capacity(nums.len());
    for &x in nums {
        // partition_point = index of the first tail that is NOT < x,
        // i.e. the lower bound of x.
        let slot = tails.partition_point(|&tail| tail < x);
        if slot == tails.len() {
            tails.push(x);
        } else {
            tails[slot] = x;
        }
    }
    tails.len()
}

/// The canonical longest strictly increasing subsequence of `nums`: among
/// all longest ones, the one whose list of **indices** is lexicographically
/// smallest. Empty input gives an empty `Vec`.
///
/// 1. `best[i]` = length of the longest strictly increasing subsequence that
///    *starts* at index `i`, filled right to left:
///    `best[i] = 1 + max(best[j])` over `j > i` with `nums[j] > nums[i]`.
/// 2. Walk left to right with `need = max(best)`: take `nums[i]` when
///    `best[i] == need` and it is larger than the last value taken, then
///    decrement `need`. Taking the *first* index that can still complete a
///    longest subsequence at every step gives the smallest index list.
///
/// Why not reconstruct from the patience piles of [`lis_length`]? That
/// yields *a* valid LIS but not this one (`[2, 3, 7, 18]` instead of
/// `[2, 5, 7, 101]` for `[10, 9, 2, 5, 3, 7, 101, 18]`).
///
/// O(n²) time, O(n) extra space.
///
/// ```
/// use dsa::algorithms::dynamicprogramming::longestincreasingsubsequence::lis_sequence;
/// assert_eq!(lis_sequence(&[10, 9, 2, 5, 3, 7, 101, 18]), vec![2, 5, 7, 101]);
/// ```
pub fn lis_sequence(nums: &[i64]) -> Vec<i64> {
    let n = nums.len();
    let mut best = vec![1usize; n];
    for i in (0..n).rev() {
        for j in i + 1..n {
            if nums[j] > nums[i] && best[j] + 1 > best[i] {
                best[i] = best[j] + 1;
            }
        }
    }
    let mut need = best.iter().copied().max().unwrap_or(0);
    let mut sequence = Vec::with_capacity(need);
    for (i, &x) in nums.iter().enumerate() {
        if need == 0 {
            break;
        }
        let extends = sequence.last().is_none_or(|&last| x > last);
        if best[i] == need && extends {
            sequence.push(x);
            need -= 1;
        }
    }
    sequence
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A strictly increasing subsequence of `nums`, checked the slow way.
    fn is_strictly_increasing_subsequence(sub: &[i64], nums: &[i64]) -> bool {
        let increasing = sub.windows(2).all(|w| w[0] < w[1]);
        let mut rest = nums.iter();
        let ordered = sub.iter().all(|x| rest.any(|y| y == x));
        increasing && ordered
    }

    #[test]
    fn classic_example() {
        let nums = [10, 9, 2, 5, 3, 7, 101, 18];
        assert_eq!(lis_length(&nums), 4);
        assert_eq!(lis_sequence(&nums), vec![2, 5, 7, 101]);
    }

    #[test]
    fn empty_and_single() {
        assert_eq!(lis_length(&[]), 0);
        assert_eq!(lis_sequence(&[]), Vec::<i64>::new());
        assert_eq!(lis_length(&[42]), 1);
        assert_eq!(lis_sequence(&[42]), vec![42]);
    }

    #[test]
    fn equal_values_do_not_extend() {
        assert_eq!(lis_length(&[7, 7, 7, 7]), 1);
        assert_eq!(lis_sequence(&[7, 7, 7, 7]), vec![7]);
        assert_eq!(lis_length(&[1, 2, 2, 3]), 3);
    }

    #[test]
    fn decreasing_input_keeps_the_first_element() {
        assert_eq!(lis_length(&[5, 4, 3, 2, 1]), 1);
        assert_eq!(lis_sequence(&[5, 4, 3, 2, 1]), vec![5]);
    }

    #[test]
    fn negatives() {
        assert_eq!(lis_sequence(&[-3, -1, -2, 0]), vec![-3, -1, 0]);
    }

    #[test]
    fn sequence_is_valid_and_as_long_as_the_length() {
        let nums = [3, 1, 4, 1, 5, 9, 2, 6, 5, 3, 5, 8, 9, 7, 9];
        let sequence = lis_sequence(&nums);
        assert_eq!(sequence.len(), lis_length(&nums));
        assert!(is_strictly_increasing_subsequence(&sequence, &nums));
    }

    #[test]
    fn does_not_mutate_input() {
        let nums = vec![3, 2, 1];
        let _ = lis_sequence(&nums);
        assert_eq!(nums, vec![3, 2, 1]);
    }
}
