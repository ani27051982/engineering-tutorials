//! The math lessons checked against each other: for every prime p from the
//! sieve, the extended-Euclid inverse equals Fermat's `a^(p-2) mod p` from
//! fast power; gcd · lcm = |a · b|; and the sieve agrees with "no smaller
//! prime divides it".
//!
//! Author: Animesh Kumar Dubey

use crate::support::SplitMix64;
use dsa::algorithms::math::fastpower::fast_power;
use dsa::algorithms::math::gcdlcm::{gcd, lcm};
use dsa::algorithms::math::modularinverse::mod_inverse;
use dsa::algorithms::math::sieve::sieve;

#[test]
fn more_mod_inverse_equals_fermat_inverse_for_sieve_primes() {
    let mut rng = SplitMix64::new(77);
    for p in sieve(2000) {
        let p = p as i64;
        for _ in 0..5 {
            let a = rng.range(-5000, 5000);
            if a.rem_euclid(p) == 0 {
                assert!(mod_inverse(a, p).is_err(), "{a} mod {p}");
                continue;
            }
            let fermat = fast_power(a, p - 2, p).unwrap();
            assert_eq!(mod_inverse(a, p), Ok(fermat), "{a} mod {p}");
        }
    }
}

#[test]
fn more_gcd_times_lcm_is_the_product() {
    let mut rng = SplitMix64::new(78);
    for _ in 0..1000 {
        let (a, b) = (rng.range(-100_000, 100_000), rng.range(-100_000, 100_000));
        let product = u128::from(a.unsigned_abs()) * u128::from(b.unsigned_abs());
        assert_eq!(u128::from(gcd(a, b)) * lcm(a, b), product, "{a}, {b}");
        // The inverse exists exactly when gcd(a, m) == 1.
        let m = b.abs().max(2);
        assert_eq!(mod_inverse(a, m).is_ok(), gcd(a, m) == 1, "{a} mod {m}");
    }
}

#[test]
fn more_sieve_matches_trial_division_by_smaller_primes() {
    let primes = sieve(5000);
    for n in 2..=5000usize {
        let has_prime_factor = primes
            .iter()
            .take_while(|&&p| p * p <= n)
            .any(|&p| n % p == 0);
        assert_eq!(primes.binary_search(&n).is_ok(), !has_prime_factor, "{n}");
    }
}
