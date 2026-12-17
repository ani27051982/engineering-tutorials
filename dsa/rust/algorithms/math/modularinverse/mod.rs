//! # Modular inverse
//!
//! The `x` with `a·x ≡ 1 (mod m)`: division in modular arithmetic. It
//! exists exactly when `gcd(a, m) = 1`, and the extended Euclidean
//! algorithm finds it in O(log m).
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Why [`mod_inverse`] has no answer.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ModInverseError {
    /// The modulus is below 2 (every number is 0 modulo 1).
    ModulusTooSmall(i64),
    /// `gcd(a, m) != 1`, so no inverse exists (this includes `a ≡ 0`).
    NotInvertible {
        /// The value that has no inverse.
        a: i64,
        /// The modulus.
        m: i64,
    },
}

impl fmt::Display for ModInverseError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::ModulusTooSmall(m) => write!(f, "modulus {m} is below 2"),
            Self::NotInvertible { a, m } => {
                write!(f, "{a} has no inverse modulo {m} (they share a factor)")
            }
        }
    }
}

impl std::error::Error for ModInverseError {}

/// The inverse of `a` modulo `m`: the `x` in `[1, m)` with
/// `a·x ≡ 1 (mod m)`. A negative `a` is first reduced into `[0, m)`.
///
/// **Extended Euclid** keeps, next to each remainder `r` of Euclid's
/// algorithm, a coefficient `s` with `s·a ≡ r (mod m)`:
///
/// ```text
/// (r0, s0) = (m, 0)    (r1, s1) = (a mod m, 1)
/// while r1 != 0: q = r0 / r1
///                (r0, r1) = (r1, r0 - q·r1);  (s0, s1) = (s1, s0 - q·s1)
/// ```
///
/// When `r1` reaches 0, `r0 = gcd(a, m)`; if it is 1 then `s0·a ≡ 1`, and
/// `s0` may be negative, so it is normalised into `[0, m)` (returning the
/// raw coefficient is the classic bug: `-3` mod 11 must give 7, not -4).
/// Coefficients are kept in `i128`, so no `i64` input overflows.
///
/// For a prime `m`, Fermat's little theorem gives the same answer as
/// `a^(m-2) mod m` (see `algorithms::math::fastpower`).
///
/// O(log m) time, O(1) space.
///
/// # Errors
/// [`ModInverseError::ModulusTooSmall`] if `m < 2`;
/// [`ModInverseError::NotInvertible`] if `gcd(a, m) != 1`.
///
/// ```
/// use dsa::algorithms::math::modularinverse::mod_inverse;
/// assert_eq!(mod_inverse(3, 11), Ok(4)); // 3 * 4 = 12 = 1 (mod 11)
/// assert_eq!(mod_inverse(-3, 11), Ok(7));
/// assert!(mod_inverse(2, 4).is_err());
/// ```
pub fn mod_inverse(a: i64, m: i64) -> Result<i64, ModInverseError> {
    if m < 2 {
        return Err(ModInverseError::ModulusTooSmall(m));
    }
    let modulus = i128::from(m);
    let (mut r0, mut r1) = (modulus, i128::from(a).rem_euclid(modulus));
    let (mut s0, mut s1) = (0i128, 1i128);
    while r1 != 0 {
        let q = r0 / r1;
        (r0, r1) = (r1, r0 - q * r1);
        (s0, s1) = (s1, s0 - q * s1);
    }
    if r0 != 1 {
        return Err(ModInverseError::NotInvertible { a, m });
    }
    // In [0, m) and m fits in i64, so the conversion cannot fail.
    i64::try_from(s0.rem_euclid(modulus)).map_err(|_| ModInverseError::NotInvertible { a, m })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn examples() {
        assert_eq!(mod_inverse(3, 11), Ok(4));
        assert_eq!(mod_inverse(10, 17), Ok(12));
        assert_eq!(mod_inverse(1, 2), Ok(1));
        assert_eq!(mod_inverse(1, 7), Ok(1));
        assert_eq!(mod_inverse(7, 1_000_003), Ok(714_288));
    }

    #[test]
    fn negative_and_large_a_are_reduced() {
        assert_eq!(mod_inverse(-3, 11), Ok(7));
        assert_eq!(mod_inverse(14, 11), Ok(4));
    }

    #[test]
    fn result_really_is_an_inverse() {
        let m = 1_000_000_007;
        for a in [2, 3, 12_345, 999_999_999, -17] {
            let x = mod_inverse(a, m).unwrap();
            assert!((1..m).contains(&x));
            assert_eq!((i128::from(a) * i128::from(x)).rem_euclid(i128::from(m)), 1);
        }
    }

    #[test]
    fn huge_modulus_does_not_overflow() {
        let m = i64::MAX; // 2^63 - 1 = 7^2 * 73 * 127 * 337 * 92737 * 649657
        let x = mod_inverse(2, m).unwrap();
        assert_eq!((2 * i128::from(x)) % i128::from(m), 1);
    }

    #[test]
    fn errors() {
        assert_eq!(
            mod_inverse(2, 4),
            Err(ModInverseError::NotInvertible { a: 2, m: 4 })
        );
        assert!(mod_inverse(6, 9).is_err());
        assert!(mod_inverse(0, 5).is_err());
        assert_eq!(mod_inverse(5, 1), Err(ModInverseError::ModulusTooSmall(1)));
        assert_eq!(mod_inverse(5, 0), Err(ModInverseError::ModulusTooSmall(0)));
        assert_eq!(
            ModInverseError::ModulusTooSmall(1).to_string(),
            "modulus 1 is below 2"
        );
    }
}
