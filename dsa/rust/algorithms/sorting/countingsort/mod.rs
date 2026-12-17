//! # Counting sort
//!
//! Count how often each integer key occurs, turn the counts into end
//! positions with a prefix sum, then drop every element into its slot. No
//! comparisons at all: O(n + k) time and O(n + k) space, where
//! `k = max - min + 1`. Stable, which is what lets radix sort use it digit
//! by digit.
//!
//! Author: Animesh Kumar Dubey

use crate::DsaError;

/// Largest `max - min + 1` that [`counting_sort`] will allocate a table for.
pub const COUNTING_SORT_MAX_RANGE: u128 = 1 << 24;

/// Counting sort for integers: returns a new sorted `Vec`; the input is not
/// modified.
///
/// O(n + k) time and O(n + k) space where `k = max - min + 1`, so it shines
/// when the range is small (ages, scores, bytes) and is wasteful otherwise.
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
    counting_sort_by_key(input, |&value| value)
}

/// Stable counting sort of records by an integer key: records with equal
/// keys keep their input order. The input is not modified.
///
/// 1. `counts[key - min]` = how many records have that key.
/// 2. Prefix sums turn each count into the *end* (one past the last slot)
///    of that key's block in the output.
/// 3. Walk the input **right to left**, decrementing the end of the
///    record's block and placing it there. The last record of a key takes
///    the last slot, so equal keys keep their order. (Walking left to right
///    with end positions would reverse them.)
///
/// O(n + k) time and space, `k = max - min + 1`.
///
/// # Errors
/// [`DsaError::RangeTooLarge`] when `k` exceeds [`COUNTING_SORT_MAX_RANGE`].
///
/// ```
/// use dsa::algorithms::sorting::countingsort::counting_sort_by_key;
/// let records = [(2, "b"), (1, "z"), (2, "a")];
/// assert_eq!(
///     counting_sort_by_key(&records, |r| r.0)?,
///     vec![(1, "z"), (2, "b"), (2, "a")]
/// );
/// # Ok::<(), dsa::DsaError>(())
/// ```
pub fn counting_sort_by_key<T: Clone>(
    input: &[T],
    key: impl Fn(&T) -> i64,
) -> Result<Vec<T>, DsaError> {
    let keys: Vec<i64> = input.iter().map(key).collect();
    let (Some(&min), Some(&max)) = (keys.iter().min(), keys.iter().max()) else {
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
    let offset = |k: i64| (i128::from(k) - i128::from(min)) as usize;
    let mut ends = vec![0usize; range as usize];
    for &k in &keys {
        ends[offset(k)] += 1;
    }
    for i in 1..ends.len() {
        ends[i] += ends[i - 1];
    }
    // order[slot] = index of the input record that goes into `slot`.
    let mut order = vec![0usize; input.len()];
    for (index, &k) in keys.iter().enumerate().rev() {
        let end = &mut ends[offset(k)];
        *end -= 1;
        order[*end] = index;
    }
    Ok(order.into_iter().map(|i| input[i].clone()).collect())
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

    #[test]
    fn by_key_is_stable() {
        // Tags of equal keys are in descending order on purpose: a sort that
        // compared whole records would flip them.
        let records = [(3, 'z'), (-1, 'y'), (3, 'x'), (-1, 'w'), (0, 'v')];
        assert_eq!(
            counting_sort_by_key(&records, |r| r.0),
            Ok(vec![(-1, 'y'), (-1, 'w'), (0, 'v'), (3, 'z'), (3, 'x')])
        );
    }

    #[test]
    fn by_key_checks_the_key_range() {
        let records = [(i64::MIN, ()), (i64::MAX, ())];
        assert!(counting_sort_by_key(&records, |r| r.0).is_err());
    }
}
