//! Named regressions for the math lessons. Each test name states the bug it
//! guards against.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::math::fastpower::fast_power;
use dsa::algorithms::math::gcdlcm::{gcd, lcm};
use dsa::algorithms::math::modularinverse::mod_inverse;
use dsa::algorithms::math::sieve::sieve;

#[test]
fn gcd_is_never_negative() {
    // Bug: `%` on negative operands gives -6 for gcd(-12, -18).
    assert_eq!(gcd(-12, -18), 6);
}

#[test]
fn lcm_divides_before_multiplying_and_handles_zero() {
    // Bugs: a*b overflows 32-bit arithmetic for 123456 * 789012;
    // lcm(0, 0) divides by gcd = 0.
    assert_eq!(lcm(123_456, 789_012), 8_117_355_456);
    assert_eq!(lcm(0, 0), 0);
}

#[test]
fn sieve_includes_n_itself() {
    // Bug: a `< n` bound drops 97 from sieve(97).
    assert_eq!(sieve(97).last(), Some(&97));
}

#[test]
fn sieve_of_a_negative_bound_is_empty_without_allocating() {
    // Bug: `vec![true; n + 1]` with a negative n wraps to a huge size.
    assert!(sieve(-1_000_000_000).is_empty());
}

#[test]
fn fast_power_normalises_negative_bases_and_modulus_one() {
    // Bugs: (-2)^3 mod 5 = -3 instead of 2; returning 1 for exp 0 mod 1.
    assert_eq!(fast_power(-2, 3, 5), Ok(2));
    assert_eq!(fast_power(5, 0, 1), Ok(0));
}

#[test]
fn mod_inverse_normalises_the_coefficient_and_fails_without_inverse() {
    // Bugs: returning the raw Bezout coefficient -4 for -3 mod 11; returning
    // 0 or 1 when gcd(a, m) != 1.
    assert_eq!(mod_inverse(-3, 11), Ok(7));
    assert!(mod_inverse(2, 4).is_err());
}
