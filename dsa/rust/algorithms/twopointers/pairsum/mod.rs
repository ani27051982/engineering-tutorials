//! # Pair sum in a sorted array
//!
//! Find two positions whose values add up to a target. Pointers start at
//! both ends and walk inward: O(n) time, O(1) space, instead of trying all
//! O(n²) pairs.
//!
//! Author: Animesh Kumar Dubey

/// Indices `(i, j)` with `i < j` and `sorted[i] + sorted[j] == target`, or
/// `None` (the fixtures write a pair as `[i, j]` and "none" as `[]`).
/// `sorted` must be ascending.
///
/// Start at both ends. If the sum is too small, only moving `i` right can
/// increase it; if too large, only moving `j` left can decrease it. So every
/// step safely rules out one index. O(n).
///
/// ```
/// use dsa::algorithms::twopointers::pairsum::pair_sum;
/// assert_eq!(pair_sum(&[1, 2, 4, 7, 11, 15], 15), Some((2, 4)));
/// assert_eq!(pair_sum(&[1, 2, 3], 7), None);
/// ```
pub fn pair_sum(sorted: &[i64], target: i64) -> Option<(usize, usize)> {
    if sorted.is_empty() {
        return None;
    }
    let (mut i, mut j) = (0, sorted.len() - 1);
    while i < j {
        // Widen to i128 so two large i64 values cannot overflow.
        let sum = i128::from(sorted[i]) + i128::from(sorted[j]);
        let target = i128::from(target);
        if sum == target {
            return Some((i, j));
        }
        if sum < target {
            i += 1;
        } else {
            j -= 1;
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_pairs() {
        assert_eq!(pair_sum(&[-3, -1, 0, 2, 5], -1), Some((0, 3)));
        assert_eq!(pair_sum(&[2, 2, 3, 3], 6), Some((2, 3)));
    }

    #[test]
    fn never_pairs_an_element_with_itself() {
        assert_eq!(pair_sum(&[], 0), None);
        assert_eq!(pair_sum(&[5], 10), None);
    }

    #[test]
    fn does_not_overflow() {
        assert_eq!(pair_sum(&[i64::MAX - 1, i64::MAX], -1), None);
    }
}
