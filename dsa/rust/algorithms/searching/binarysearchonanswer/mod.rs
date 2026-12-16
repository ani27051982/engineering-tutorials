//! # Binary search on the answer
//!
//! Binary search does not need an array: it needs a yes/no question that is
//! true for every candidate up to some point and false after it (or the
//! other way round). Search the range of possible *answers* for that point.
//! The worked example is [`integer_sqrt`].

use std::cmp::Ordering;

/// Largest `r` with `r * r <= n`: binary search on the *answer* instead of
/// on an array. The predicate `r * r <= n` is true then false as `r` grows,
/// which is all binary search needs. O(log n) (32 steps for a `u64`).
///
/// ```
/// use dsa::algorithms::searching::binarysearchonanswer::integer_sqrt;
/// assert_eq!(integer_sqrt(15), 3);
/// assert_eq!(integer_sqrt(16), 4);
/// assert_eq!(integer_sqrt(u64::MAX), 4_294_967_295);
/// ```
pub fn integer_sqrt(n: u64) -> u64 {
    // Search r in [0, 2^32): the square root of any u64 is below 2^32.
    let (mut lo, mut hi): (u64, u64) = (0, 1 << 32);
    // Invariant: lo*lo <= n and hi*hi > n, so the answer is in [lo, hi).
    while hi - lo > 1 {
        let mid = lo + (hi - lo) / 2;
        // Compare in u128 so mid * mid cannot overflow.
        match (u128::from(mid) * u128::from(mid)).cmp(&u128::from(n)) {
            Ordering::Greater => hi = mid,
            _ => lo = mid,
        }
    }
    lo
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn integer_sqrt_matches_definition() {
        for n in 0..2_000u64 {
            let r = integer_sqrt(n);
            assert!(r * r <= n && (r + 1) * (r + 1) > n, "n = {n}");
        }
    }

    #[test]
    fn integer_sqrt_extremes() {
        assert_eq!(integer_sqrt(0), 0);
        assert_eq!(integer_sqrt(1), 1);
        assert_eq!(integer_sqrt(u64::MAX), u64::from(u32::MAX));
        let big = u64::from(u32::MAX) * u64::from(u32::MAX);
        assert_eq!(integer_sqrt(big), u64::from(u32::MAX));
        assert_eq!(integer_sqrt(big - 1), u64::from(u32::MAX) - 1);
    }
}
