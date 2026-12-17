//! # Bucket sort
//!
//! Scatter the values into `n` buckets that each cover an equal slice of
//! the value range, sort each (small) bucket with insertion sort, and
//! concatenate. O(n) expected on uniformly spread data, O(n²) worst case,
//! O(n) extra space. Stable with the choices made here.
//!
//! Author: Animesh Kumar Dubey

use crate::algorithms::sorting::insertionsort::insertion_sort;

/// Bucket sort for integers: returns a new sorted `Vec`; the input is not
/// modified.
///
/// With `n = len` buckets, value `x` goes to bucket
/// `(x - min) * n / (max - min + 1)` (integer division). Dividing by
/// `max - min + 1`, not `max - min`, keeps the index in `0..n` even for the
/// maximum. The product is computed in `i128`, since `(x - min) * n` easily
/// passes 32 bits (and can pass 64 for extreme keys).
///
/// O(n) expected when the values are spread uniformly (each bucket holds
/// O(1) values); O(n²) when they all land in one bucket. O(n) extra space.
/// Stable: values are distributed in input order and insertion sort is
/// stable.
///
/// ```
/// use dsa::algorithms::sorting::bucketsort::bucket_sort;
/// assert_eq!(bucket_sort(&[10, 0, 10, 5]), vec![0, 5, 10, 10]);
/// ```
pub fn bucket_sort(input: &[i64]) -> Vec<i64> {
    let n = input.len();
    let (Some(&min), Some(&max)) = (input.iter().min(), input.iter().max()) else {
        return Vec::new();
    };
    let width = i128::from(max) - i128::from(min) + 1;
    let mut buckets: Vec<Vec<i64>> = vec![Vec::new(); n];
    for &value in input {
        // 0 <= value - min < width, so the index is in 0..n.
        let index = (i128::from(value) - i128::from(min)) * n as i128 / width;
        buckets[index as usize].push(value);
    }
    buckets
        .iter()
        .flat_map(|bucket| insertion_sort(bucket))
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::check_sorts_i64;

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("bucket_sort", bucket_sort);
    }

    #[test]
    fn maximum_lands_in_the_last_bucket() {
        // Bug guarded: dividing by (max - min) puts the maximum in bucket n,
        // one past the end.
        assert_eq!(bucket_sort(&[10, 0, 10, 5]), vec![0, 5, 10, 10]);
    }

    #[test]
    fn handles_wide_and_extreme_ranges() {
        let input = [1_000_000_000, -1_000_000_000, 0, 999_999_999];
        assert_eq!(
            bucket_sort(&input),
            vec![-1_000_000_000, 0, 999_999_999, 1_000_000_000]
        );
        assert_eq!(
            bucket_sort(&[i64::MAX, i64::MIN, 0]),
            vec![i64::MIN, 0, i64::MAX]
        );
    }

    #[test]
    fn all_equal_values_share_one_bucket() {
        assert_eq!(bucket_sort(&[3, 3, 3]), vec![3, 3, 3]);
    }
}
