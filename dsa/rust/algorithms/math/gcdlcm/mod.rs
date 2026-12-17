//! # GCD and LCM
//!
//! The greatest common divisor by Euclid's algorithm, the oldest algorithm
//! still in daily use, and the least common multiple derived from it.
//! O(log min(|a|, |b|)).
//!
//! Author: Animesh Kumar Dubey

/// The greatest common divisor of `a` and `b`, always `>= 0`.
/// `gcd(a, 0) = |a|` and `gcd(0, 0) = 0` (every number divides 0).
///
/// **Euclid:** `gcd(a, b) = gcd(b, a mod b)`, because any common divisor
/// of `a` and `b` also divides `a - q·b`. Stop when `b = 0`. Working on
/// absolute values (`unsigned_abs`) avoids negative remainders, which
/// would give a negative gcd, and the `u64` result can hold
/// `|i64::MIN| = 2^63`.
///
/// O(log min(|a|, |b|)) steps: the remainder at least halves every two
/// steps (consecutive Fibonacci numbers are the worst case).
///
/// ```
/// use dsa::algorithms::math::gcdlcm::gcd;
/// assert_eq!(gcd(12, 18), 6);
/// assert_eq!(gcd(-4, -6), 2);
/// assert_eq!(gcd(0, 0), 0);
/// ```
pub fn gcd(a: i64, b: i64) -> u64 {
    let (mut a, mut b) = (a.unsigned_abs(), b.unsigned_abs());
    while b != 0 {
        (a, b) = (b, a % b);
    }
    a
}

/// The least common multiple of `a` and `b`, always `>= 0`; 0 if either is
/// 0 (and no division by `gcd(0, 0) = 0` happens).
///
/// `lcm = |a| / gcd(a, b) * |b|`, **dividing first**: `|a| * |b|` can
/// overflow long before the lcm does (in 32-bit arithmetic
/// `123456 * 789012` already overflows, though the lcm is 8117355456).
/// The result is `u128` because the lcm of two `i64` values can need up to
/// 126 bits, so no input overflows.
///
/// O(log min(|a|, |b|)).
///
/// ```
/// use dsa::algorithms::math::gcdlcm::lcm;
/// assert_eq!(lcm(12, 18), 36);
/// assert_eq!(lcm(123_456, 789_012), 8_117_355_456);
/// assert_eq!(lcm(0, 5), 0);
/// ```
pub fn lcm(a: i64, b: i64) -> u128 {
    if a == 0 || b == 0 {
        return 0;
    }
    let g = gcd(a, b);
    u128::from(a.unsigned_abs() / g) * u128::from(b.unsigned_abs())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn gcd_examples() {
        assert_eq!(gcd(12, 18), 6);
        assert_eq!(gcd(18, 12), 6);
        assert_eq!(gcd(17, 13), 1);
        assert_eq!(gcd(1_048_576, 32_768), 32_768);
    }

    #[test]
    fn gcd_zero_and_signs() {
        assert_eq!(gcd(0, 0), 0);
        assert_eq!(gcd(0, 5), 5);
        assert_eq!(gcd(-7, 0), 7);
        assert_eq!(gcd(-12, 18), 6);
        assert_eq!(gcd(12, -18), 6);
        assert_eq!(gcd(i64::MIN, 0), 1 << 63);
    }

    #[test]
    fn lcm_examples() {
        assert_eq!(lcm(12, 18), 36);
        assert_eq!(lcm(-4, -6), 12);
        assert_eq!(lcm(0, 0), 0);
        assert_eq!(lcm(7, 0), 0);
        assert_eq!(lcm(123_456, 789_012), 8_117_355_456);
    }

    #[test]
    fn lcm_of_huge_coprimes_does_not_overflow() {
        assert_eq!(
            lcm(i64::MAX, i64::MAX - 1),
            i64::MAX as u128 * (i64::MAX - 1) as u128
        );
    }

    #[test]
    fn gcd_times_lcm_is_the_product() {
        for (a, b) in [(4, 6), (21, 6), (-9, 12), (35, 64)] {
            assert_eq!(
                u128::from(gcd(a, b)) * lcm(a, b),
                u128::from(a.unsigned_abs() * b.unsigned_abs())
            );
        }
    }
}
