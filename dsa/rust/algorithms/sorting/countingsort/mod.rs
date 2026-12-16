//! # Counting sort
//!
//! Count how often each integer value occurs, then write the values out in
//! order. No comparisons at all: O(n + k) time and O(k) space, where
//! `k = max - min + 1`.

use crate::DsaError;

/// Largest `max - min + 1` that [`counting_sort`] will allocate a table for.
pub const COUNTING_SORT_MAX_RANGE: u128 = 1 << 24;

/// Counting sort for integers: returns a new sorted `Vec`; the input is not
/// modified.
///
/// O(n + k) time and O(k) space where `k = max - min + 1`, so it shines when
/// the range is small (ages, scores, bytes) and is wasteful otherwise.
///
/// # Errors
/// [`DsaError::RangeTooLarge`] when `k` exceeds [`COUNTING_SORT_MAX_RANGE`],
/// instead of trying to allocate a huge table.
///
/// ```
/// use dsa::algorithms::sorting::countingsort::counting_sort;
/// assert_eq!(counting_sort(&[3, -1, 3, 0]), Ok(vec![-1, 0, 3, 3]));
/// assert!(counting_sort(&[i64::MIN, i64::MAX]).is_err());
/// ```
pub fn counting_sort(input: &[i64]) -> Result<Vec<i64>, DsaError> {
    let (Some(&min), Some(&max)) = (input.iter().min(), input.iter().max()) else {
        return Ok(Vec::new());
    };
    // i128 because `max - min` overflows i64 for extreme inputs.
    let range = (i128::from(max) - i128::from(min) + 1) as u128;
    if range > COUNTING_SORT_MAX_RANGE {
        return Err(DsaError::RangeTooLarge {
            range,
            limit: COUNTING_SORT_MAX_RANGE,
        });
    }
    // Both casts are safe: range <= 2^24 and each offset is < range.
    let mut counts = vec![0usize; range as usize];
    for &value in input {
        counts[(i128::from(value) - i128::from(min)) as usize] += 1;
    }
    let mut out = Vec::with_capacity(input.len());
    for (offset, &count) in counts.iter().enumerate() {
        let value = (i128::from(min) + offset as i128) as i64;
        out.extend(std::iter::repeat_n(value, count));
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::check_sorts_i64;

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("counting_sort", |xs| {
            counting_sort(xs).expect("small range")
        });
    }

    #[test]
    fn rejects_huge_ranges() {
        assert!(matches!(
            counting_sort(&[0, 1 << 40]),
            Err(DsaError::RangeTooLarge { .. })
        ));
        assert_eq!(counting_sort(&[]), Ok(vec![]));
    }

    #[test]
    fn accepts_the_largest_allowed_range() {
        let top = (COUNTING_SORT_MAX_RANGE - 1) as i64;
        assert_eq!(counting_sort(&[top, 0]), Ok(vec![0, top]));
    }
}
