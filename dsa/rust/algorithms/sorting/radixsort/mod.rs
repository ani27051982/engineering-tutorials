//! # Radix sort (LSD, base 10)
//!
//! Sort integers one decimal digit at a time, least significant digit
//! first, with a stable distribution per digit. Because each pass is
//! stable, the order produced by the lower digits survives as the tie-break
//! of the higher ones. O(d · (n + 10)) time for `d` digits, O(n) extra
//! space, stable.
//!
//! Author: Animesh Kumar Dubey

/// The number base: one pass per decimal digit.
const BASE: u64 = 10;

/// LSD radix sort for integers (negatives included): returns a new sorted
/// `Vec`; the input is not modified.
///
/// O(d · (n + 10)) where `d` is the number of decimal digits of
/// `max - min` (at most 20 for `i64`), O(n) extra space. Stable.
///
/// ```
/// use dsa::algorithms::sorting::radixsort::radix_sort;
/// assert_eq!(radix_sort(&[170, -45, 75, -90, 802, 2]), vec![-90, -45, 2, 75, 170, 802]);
/// ```
pub fn radix_sort(input: &[i64]) -> Vec<i64> {
    radix_sort_by_key(input, |&value| value)
}

/// Stable LSD radix sort of records by an integer key. The input is not
/// modified.
///
/// **Negative keys**: digits of a negative number are awkward (`-45 % 10`
/// is `-5` in Rust but `5` in Python), so every key is first shifted by the
/// minimum: `key - min >= 0`. The shift keeps the order, and because whole
/// records move (never the shifted numbers), nothing needs shifting back.
/// The shifted keys are `u64` (`max - min` of two `i64` always fits).
///
/// Passes run for `place = 1, 10, 100, ...` while `place <= max - min`
/// (always at least one pass). Each pass is a stable counting
/// distribution on one digit.
///
/// O(d · (n + 10)) time, O(n) extra space.
///
/// ```
/// use dsa::algorithms::sorting::radixsort::radix_sort_by_key;
/// let records = [(45, "e"), (2, "a"), (45, "b")];
/// assert_eq!(radix_sort_by_key(&records, |r| r.0), vec![(2, "a"), (45, "e"), (45, "b")]);
/// ```
pub fn radix_sort_by_key<T: Clone>(input: &[T], key: impl Fn(&T) -> i64) -> Vec<T> {
    let keys: Vec<i64> = input.iter().map(key).collect();
    let (Some(&min), Some(&max)) = (keys.iter().min(), keys.iter().max()) else {
        return Vec::new();
    };
    // In i128 so `key - min` cannot overflow; the result fits in u64.
    let shifted: Vec<u64> = keys
        .iter()
        .map(|&k| (i128::from(k) - i128::from(min)) as u64)
        .collect();
    let span = (i128::from(max) - i128::from(min)) as u64;
    // `order` is the current permutation of input indexes; each pass
    // reorders it by one digit. Moving indexes instead of records avoids
    // cloning `T` on every pass.
    let mut order: Vec<usize> = (0..input.len()).collect();
    let mut place: u64 = 1;
    loop {
        order = distribute_by_digit(&order, &shifted, place);
        // Stop when the next digit would be 0 for every key. checked_mul
        // guards the last possible place (10^19) of a u64.
        match place.checked_mul(BASE) {
            Some(next) if next <= span => place = next,
            _ => break,
        }
    }
    order.into_iter().map(|i| input[i].clone()).collect()
}

/// One stable pass: reorders `order` by the digit of `shifted[i]` at
/// `place`, keeping the current order among equal digits (a counting sort
/// with 10 buckets). O(n + 10).
fn distribute_by_digit(order: &[usize], shifted: &[u64], place: u64) -> Vec<usize> {
    let digit = |i: usize| ((shifted[i] / place) % BASE) as usize;
    // starts[d] = first output slot of digit d (prefix sums of the counts).
    let mut starts = [0usize; BASE as usize];
    for &i in order {
        starts[digit(i)] += 1;
    }
    let mut total = 0;
    for slot in starts.iter_mut() {
        let count = *slot;
        *slot = total;
        total += count;
    }
    // Left to right with start positions: equal digits keep their order.
    let mut out = vec![0usize; order.len()];
    for &i in order {
        let start = &mut starts[digit(i)];
        out[*start] = i;
        *start += 1;
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::algorithms::sorting::testsupport::check_sorts_i64;

    #[test]
    fn sorts_edge_cases_without_mutating_input() {
        check_sorts_i64("radix_sort", radix_sort);
    }

    #[test]
    fn handles_negative_numbers() {
        // Bug guarded: taking digits of negative keys directly.
        assert_eq!(
            radix_sort(&[170, -45, 75, -90, -802, 24, -2, 66, 0]),
            vec![-802, -90, -45, -2, 0, 24, 66, 75, 170]
        );
    }

    #[test]
    fn handles_the_full_i64_range() {
        // max - min = 2^64 - 1 has 20 digits; the last place is 10^19.
        let input = [i64::MAX, 0, i64::MIN, -1, 1, i64::MAX - 9];
        let mut expected = input.to_vec();
        expected.sort();
        assert_eq!(radix_sort(&input), expected);
    }

    #[test]
    fn makes_one_pass_when_all_keys_are_equal() {
        assert_eq!(radix_sort(&[5, 5, 5]), vec![5, 5, 5]);
    }

    #[test]
    fn by_key_is_stable() {
        let records = [
            (170, 'f'),
            (45, 'e'),
            (170, 'd'),
            (802, 'c'),
            (45, 'b'),
            (2, 'a'),
        ];
        assert_eq!(
            radix_sort_by_key(&records, |r| r.0),
            vec![
                (2, 'a'),
                (45, 'e'),
                (45, 'b'),
                (170, 'f'),
                (170, 'd'),
                (802, 'c')
            ]
        );
    }

    #[test]
    fn one_digit_pass_is_stable() {
        // Keys 12 and 2 share digit 2 at place 1; 12 comes first in `order`.
        assert_eq!(
            distribute_by_digit(&[0, 1, 2], &[12, 5, 2], 1),
            vec![0, 2, 1]
        );
    }
}
