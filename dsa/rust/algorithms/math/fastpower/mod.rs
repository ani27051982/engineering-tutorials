//! # Fast power (modular exponentiation)
//!
//! `base^exp mod m` with O(log exp) multiplications instead of `exp`, by
//! squaring: `b^13 = b^8 · b^4 · b^1` (13 = 1101 in binary). The engine of
//! RSA, Diffie-Hellman and Fermat-based modular inverses.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// The largest modulus [`fast_power`] accepts: `(MAX_MODULUS - 1)^2 < 2^53`,
/// so a product of two residues is exact even as a double, and every
/// language of the course gives the same answers.
pub const MAX_MODULUS: i64 = 94_906_265;

/// Why [`fast_power`] rejected its input.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum FastPowerError {
    /// The exponent is negative (that would need a modular inverse).
    NegativeExponent(i64),
    /// The modulus is not in `1..=MAX_MODULUS`.
    ModulusOutOfRange(i64),
}

impl fmt::Display for FastPowerError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::NegativeExponent(e) => write!(f, "exponent {e} is negative"),
            Self::ModulusOutOfRange(m) => {
                write!(f, "modulus {m} is not in 1..={MAX_MODULUS}")
            }
        }
    }
}

impl std::error::Error for FastPowerError {}

/// `base^exp mod modulus`, in `[0, modulus)`, by square-and-multiply.
///
/// 1. Normalise the base into `[0, modulus)`: `((base % m) + m) % m`, so a
///    negative base never produces a negative result (`rem_euclid` does
///    exactly this).
/// 2. `result = 1 % m` (so anything mod 1 is 0, and `0^0 = 1` otherwise).
/// 3. While `exp > 0`: if the lowest bit of `exp` is set, multiply the
///    result by the current base; square the base; shift `exp` right.
///    After k rounds the base holds `base^(2^k)`, so the result collects
///    exactly the powers named by the set bits of `exp`.
///
/// Every product is of two values below `modulus`, so it stays far below
/// `i64::MAX` (and below 2⁵³, see [`MAX_MODULUS`]).
///
/// O(log exp) multiplications, O(1) space.
///
/// # Errors
/// [`FastPowerError::NegativeExponent`] if `exp < 0`;
/// [`FastPowerError::ModulusOutOfRange`] if `modulus < 1` or
/// `modulus > MAX_MODULUS`.
///
/// ```
/// use dsa::algorithms::math::fastpower::fast_power;
/// assert_eq!(fast_power(2, 10, 1000), Ok(24));
/// assert_eq!(fast_power(-2, 3, 5), Ok(2));
/// assert_eq!(fast_power(5, 3, 1), Ok(0));
/// ```
pub fn fast_power(base: i64, exp: i64, modulus: i64) -> Result<i64, FastPowerError> {
    if exp < 0 {
        return Err(FastPowerError::NegativeExponent(exp));
    }
    if !(1..=MAX_MODULUS).contains(&modulus) {
        return Err(FastPowerError::ModulusOutOfRange(modulus));
    }
    let mut base = base.rem_euclid(modulus);
    let mut exp = exp;
    let mut result = 1 % modulus;
    while exp > 0 {
        if exp & 1 == 1 {
            result = result * base % modulus;
        }
        base = base * base % modulus;
        exp >>= 1;
    }
    Ok(result)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn small_powers() {
        assert_eq!(fast_power(2, 10, 1000), Ok(24));
        assert_eq!(fast_power(3, 200, 13), Ok(9));
        assert_eq!(fast_power(10, 18, 1_000_003), Ok(999_976));
    }

    #[test]
    fn zero_exponent_and_zero_base() {
        assert_eq!(fast_power(2, 0, 7), Ok(1));
        assert_eq!(fast_power(0, 0, 7), Ok(1));
        assert_eq!(fast_power(0, 5, 7), Ok(0));
    }

    #[test]
    fn modulus_one_gives_zero() {
        assert_eq!(fast_power(5, 3, 1), Ok(0));
        assert_eq!(fast_power(5, 0, 1), Ok(0));
    }

    #[test]
    fn negative_base_is_normalised() {
        assert_eq!(fast_power(-2, 3, 5), Ok(2));
        assert_eq!(fast_power(-7, 2, 10), Ok(9));
        assert_eq!(fast_power(i64::MIN, 1, 7), Ok(i64::MIN.rem_euclid(7)));
    }

    #[test]
    fn largest_modulus() {
        assert_eq!(fast_power(2, 62, MAX_MODULUS), Ok(22_169_369));
        assert_eq!(
            fast_power(MAX_MODULUS - 1, 2, MAX_MODULUS),
            Ok(1),
            "(m-1)^2 = 1 mod m"
        );
    }

    #[test]
    fn agrees_with_repeated_multiplication() {
        for base in -5..=5 {
            for exp in 0..20 {
                let slow = (0..exp).fold(1i64, |acc, _| (acc * base).rem_euclid(97));
                assert_eq!(fast_power(base, exp, 97), Ok(slow % 97), "{base}^{exp}");
            }
        }
    }

    #[test]
    fn errors() {
        assert_eq!(
            fast_power(2, -1, 5),
            Err(FastPowerError::NegativeExponent(-1))
        );
        assert_eq!(
            fast_power(2, 3, 0),
            Err(FastPowerError::ModulusOutOfRange(0))
        );
        assert_eq!(
            fast_power(2, 3, MAX_MODULUS + 1),
            Err(FastPowerError::ModulusOutOfRange(MAX_MODULUS + 1))
        );
        assert_eq!(
            FastPowerError::NegativeExponent(-1).to_string(),
            "exponent -1 is negative"
        );
    }
}
