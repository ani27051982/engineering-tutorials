//! # Count set bits (population count)
//!
//! How many 1 bits an integer has. Brian Kernighan's trick `n &= n - 1`
//! clears the lowest set bit, so the loop runs once per set bit rather
//! than once per bit position.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// The input is outside `0..2^31`, the range every language of this course
/// can represent the same way.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct OutOfRange(pub i64);

impl fmt::Display for OutOfRange {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{} is not in 0..2^31", self.0)
    }
}

impl std::error::Error for OutOfRange {}

/// The number of 1 bits in `n`, for `0 <= n < 2^31`.
///
/// `n - 1` flips the lowest set bit to 0 and every 0 below it to 1, so
/// `n & (n - 1)` is `n` without its lowest set bit:
///
/// ```text
/// n         = 1011 0100
/// n - 1     = 1011 0011
/// n & (n-1) = 1011 0000
/// ```
///
/// Count how many times that can happen before `n` is 0. The range is
/// checked **first**: for a negative number, a loop that shifts right
/// with sign extension (`n >>= 1`) would never reach 0. Rust's own
/// `u32::count_ones` compiles to a single CPU instruction where available.
///
/// O(number of set bits) time, at most 31 iterations; O(1) space.
///
/// # Errors
/// [`OutOfRange`] if `n < 0` or `n >= 2^31`.
///
/// ```
/// use dsa::algorithms::bitmanipulation::countsetbits::count_set_bits;
/// assert_eq!(count_set_bits(0b1011_0100), Ok(4));
/// assert!(count_set_bits(-1).is_err());
/// ```
pub fn count_set_bits(n: i64) -> Result<u32, OutOfRange> {
    if !(0..1 << 31).contains(&n) {
        return Err(OutOfRange(n));
    }
    let mut n = n;
    let mut count = 0;
    while n != 0 {
        n &= n - 1; // clear the lowest set bit
        count += 1;
    }
    Ok(count)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn small_values() {
        assert_eq!(count_set_bits(0), Ok(0));
        assert_eq!(count_set_bits(1), Ok(1));
        assert_eq!(count_set_bits(7), Ok(3));
        assert_eq!(count_set_bits(8), Ok(1));
        assert_eq!(count_set_bits(682), Ok(5)); // 0b10_1010_1010
    }

    #[test]
    fn range_limits() {
        assert_eq!(count_set_bits((1 << 31) - 1), Ok(31));
        assert_eq!(count_set_bits(1 << 30), Ok(1));
        assert_eq!(count_set_bits(1 << 31), Err(OutOfRange(1 << 31)));
        assert_eq!(count_set_bits(-1), Err(OutOfRange(-1)));
        assert_eq!(OutOfRange(-1).to_string(), "-1 is not in 0..2^31");
    }

    #[test]
    fn agrees_with_count_ones() {
        for n in (0..100_000).chain([12_345_678, 2_000_000_000]) {
            assert_eq!(count_set_bits(n), Ok((n as u32).count_ones()), "{n}");
        }
    }
}
