//! # Interpolation search
//!
//! Binary search always probes the middle. Interpolation search guesses
//! where the target *should* be from its value, the way you open a phone
//! book near "S" for "Smith". O(log log n) probes on uniformly spread
//! values, O(n) in the worst case, O(1) extra space. Returns the
//! **leftmost** match.
//!
//! Author: Animesh Kumar Dubey

/// Leftmost index of `target` in the ascending slice `items`, or `None`
/// (the fixtures write that as `-1`).
///
/// While `items[lo] <= target <= items[hi]`, probe
/// `pos = lo + (target - items[lo]) * (hi - lo) / (items[hi] - items[lo])`.
/// The numerator is `>= 0` and the denominator `> 0`, so the integer
/// division is a floor; the product is computed in `i128`, because
/// `(target - items[lo]) * (hi - lo)` overflows 64 bits for wide values.
/// When `items[lo] == items[hi]` the whole range equals the target, so the
/// probe is `lo` (this also avoids dividing by zero). On a hit, step left
/// over equal neighbours to return the leftmost copy.
///
/// O(log log n) expected probes on uniformly distributed values; O(n) on
/// skewed data (for example powers of two), where each probe may move the
/// range by only one. O(1) extra space.
///
/// ```
/// use dsa::algorithms::searching::interpolationsearch::interpolation_search;
/// let items: Vec<i64> = (0..100).map(|x| x * 3).collect();
/// assert_eq!(interpolation_search(&items, 297), Some(99));
/// assert_eq!(interpolation_search(&items, 100), None);
/// assert_eq!(interpolation_search(&[7, 7, 7], 7), Some(0));
/// ```
pub fn interpolation_search(items: &[i64], target: i64) -> Option<usize> {
    if items.is_empty() {
        return None;
    }
    let (mut lo, mut hi) = (0usize, items.len() - 1);
    // Invariant: if the target is present, its leftmost copy is >= lo
    // (everything before lo is smaller) and some copy is in [lo, hi].
    while lo <= hi && items[lo] <= target && target <= items[hi] {
        let mut pos = if items[hi] == items[lo] {
            lo
        } else {
            let numerator = (i128::from(target) - i128::from(items[lo])) * (hi - lo) as i128;
            let denominator = i128::from(items[hi]) - i128::from(items[lo]);
            // 0 <= numerator / denominator <= hi - lo, so pos is in [lo, hi].
            lo + (numerator / denominator) as usize
        };
        if items[pos] == target {
            while pos > 0 && items[pos - 1] == target {
                pos -= 1;
            }
            return Some(pos);
        }
        if items[pos] < target {
            lo = pos + 1;
        } else {
            // pos > lo here (items[lo] <= target < items[pos]), so no underflow.
            hi = pos - 1;
        }
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn finds_every_element_of_uniform_data() {
        let items: Vec<i64> = (0..200).map(|x| x * 5 - 300).collect();
        for (i, &x) in items.iter().enumerate() {
            assert_eq!(interpolation_search(&items, x), Some(i));
            assert_eq!(interpolation_search(&items, x + 1), None);
        }
    }

    #[test]
    fn all_equal_values_do_not_divide_by_zero() {
        assert_eq!(interpolation_search(&[7, 7, 7, 7, 7], 7), Some(0));
        assert_eq!(interpolation_search(&[7, 7, 7, 7, 7], 8), None);
        assert_eq!(interpolation_search(&[7, 7, 7, 7, 7], 6), None);
    }

    #[test]
    fn skewed_data_and_duplicates() {
        let powers: Vec<i64> = (0..40).map(|k| 1i64 << k).collect();
        assert_eq!(interpolation_search(&powers, 1 << 20), Some(20));
        assert_eq!(interpolation_search(&powers, 3), None);
        assert_eq!(interpolation_search(&[1, 5, 5, 5, 5, 9], 5), Some(1));
    }

    #[test]
    fn extreme_values_do_not_overflow() {
        let items = [i64::MIN, -1, 0, 1, i64::MAX];
        for (i, &x) in items.iter().enumerate() {
            assert_eq!(interpolation_search(&items, x), Some(i));
        }
        assert_eq!(interpolation_search(&items, 2), None);
    }

    #[test]
    fn empty_and_out_of_range() {
        assert_eq!(interpolation_search(&[], 1), None);
        assert_eq!(interpolation_search(&[1, 3, 5], 0), None);
        assert_eq!(interpolation_search(&[1, 3, 5], 6), None);
    }
}
