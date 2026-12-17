//! `algorithms/math.json`: gcd and lcm, the sieve, fast power and the
//! modular inverse. `"error"` means the call must return `Err`.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{field, int, list, load, result, usizes};
use dsa::algorithms::math::fastpower::fast_power;
use dsa::algorithms::math::gcdlcm::{gcd, lcm};
use dsa::algorithms::math::modularinverse::mod_inverse;
use dsa::algorithms::math::sieve::sieve;

#[test]
fn gcd_lcm_fixture() {
    let fixture = load("algorithms/math.json");
    for case in list(&fixture, "gcd_lcm") {
        let (a, b) = (int(field(case, "a")), int(field(case, "b")));
        assert_eq!(gcd(a, b) as i64, int(field(case, "gcd")), "gcd({a}, {b})");
        assert_eq!(lcm(a, b) as i64, int(field(case, "lcm")), "lcm({a}, {b})");
    }
}

#[test]
fn sieve_fixture() {
    let fixture = load("algorithms/math.json");
    for case in list(&fixture, "sieve") {
        let n = int(field(case, "n"));
        assert_eq!(sieve(n), usizes(field(case, "expected")), "sieve({n})");
    }
}

#[test]
fn fast_power_fixture() {
    let fixture = load("algorithms/math.json");
    for case in list(&fixture, "fast_power") {
        let (base, exp, modulus) = (
            int(field(case, "base")),
            int(field(case, "exp")),
            int(field(case, "mod")),
        );
        assert_eq!(
            &result(fast_power(base, exp, modulus)),
            field(case, "expected"),
            "fast_power({base}, {exp}, {modulus})"
        );
    }
}

#[test]
fn mod_inverse_fixture() {
    let fixture = load("algorithms/math.json");
    for case in list(&fixture, "mod_inverse") {
        let (a, m) = (int(field(case, "a")), int(field(case, "m")));
        assert_eq!(
            &result(mod_inverse(a, m)),
            field(case, "expected"),
            "mod_inverse({a}, {m})"
        );
    }
}
