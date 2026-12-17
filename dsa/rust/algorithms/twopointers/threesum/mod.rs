//! # Three sum
//!
//! Every distinct triplet of values (from three different positions) that
//! adds up to a target. Sorting first turns the inner "find two that sum
//! to x" step into the two-pointer [`pair_sum`](super::pairsum) walk:
//! O(n²) instead of O(n³).
//!
//! Author: Animesh Kumar Dubey

/// All **distinct value triplets** `[a, b, c]` taken from three different
/// positions of `nums` with `a + b + c == target`. Each triplet is sorted
/// (`a <= b <= c`) and the list is sorted lexicographically, without
/// duplicates. Fewer than three numbers give an empty list.
///
/// 1. Sort a copy of `nums`.
/// 2. For each `i` (skipping `a[i] == a[i-1]`, which would repeat every
///    triplet starting with that value), look for pairs in `a[i+1..]`
///    summing to `target - a[i]` with two pointers `lo` and `hi`:
///    too small → `lo += 1`, too big → `hi -= 1`.
/// 3. On a hit, record it, move `lo` past every copy of `a[lo]`, and
///    decrement `hi`. Without the skips, inputs like `[0, 0, 0, 0]` would
///    report the same triplet several times.
///
/// Sums are computed in `i128`, so no `i64` input can overflow.
///
/// O(n²) time, O(n) extra space for the sorted copy.
///
/// ```
/// use dsa::algorithms::twopointers::threesum::three_sum;
/// assert_eq!(three_sum(&[-1, 0, 1, 2, -1, -4], 0), vec![[-1, -1, 2], [-1, 0, 1]]);
/// ```
pub fn three_sum(nums: &[i64], target: i64) -> Vec<[i64; 3]> {
    let mut a = nums.to_vec();
    a.sort_unstable();
    let target = i128::from(target);
    let mut triplets = Vec::new();
    for i in 0..a.len().saturating_sub(2) {
        if i > 0 && a[i] == a[i - 1] {
            continue;
        }
        let (mut lo, mut hi) = (i + 1, a.len() - 1);
        while lo < hi {
            let sum = i128::from(a[i]) + i128::from(a[lo]) + i128::from(a[hi]);
            match sum.cmp(&target) {
                std::cmp::Ordering::Less => lo += 1,
                std::cmp::Ordering::Greater => hi -= 1,
                std::cmp::Ordering::Equal => {
                    triplets.push([a[i], a[lo], a[hi]]);
                    let value = a[lo];
                    while lo < hi && a[lo] == value {
                        lo += 1;
                    }
                    hi -= 1;
                }
            }
        }
    }
    // Already in lexicographic order: `i` increases, and for a fixed `i`
    // the hits come with increasing `a[lo]`.
    triplets
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn classic_example() {
        assert_eq!(
            three_sum(&[-1, 0, 1, 2, -1, -4], 0),
            vec![[-1, -1, 2], [-1, 0, 1]]
        );
    }

    #[test]
    fn fewer_than_three_numbers() {
        assert!(three_sum(&[], 0).is_empty());
        assert!(three_sum(&[1, 2], 3).is_empty());
    }

    #[test]
    fn many_duplicates_give_one_triplet() {
        assert_eq!(three_sum(&[0, 0, 0, 0, 0], 0), vec![[0, 0, 0]]);
        assert_eq!(three_sum(&[2, 2, 2, 2, -4, -4], 0), vec![[-4, 2, 2]]);
    }

    #[test]
    fn non_zero_target() {
        assert_eq!(three_sum(&[1, 2, 3, 4, 5], 9), vec![[1, 3, 5], [2, 3, 4]]);
    }

    #[test]
    fn no_triplet() {
        assert!(three_sum(&[1, 2, 3], 100).is_empty());
    }

    #[test]
    fn extreme_values_do_not_overflow() {
        assert_eq!(
            three_sum(&[i64::MAX, i64::MAX, i64::MIN, 0], i64::MAX - 1),
            vec![[i64::MIN, i64::MAX, i64::MAX]]
        );
    }

    #[test]
    fn does_not_mutate_input() {
        let nums = vec![3, -1, -2];
        let _ = three_sum(&nums, 0);
        assert_eq!(nums, vec![3, -1, -2]);
    }
}
