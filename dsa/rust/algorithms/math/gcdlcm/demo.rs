//! # GCD and LCM demo
//!
//! A runnable tour of `gcd` (Euclid's algorithm: gcd(a, b) = gcd(b, a mod
//! b)) and `lcm` (a·b / gcd, divided first to avoid overflow); small pairs,
//! negatives, zeros, and a pair whose product would overflow if multiplied
//! first.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example math_gcdlcm
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::math::gcdlcm::{gcd, lcm};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== GCD and LCM ==");
    // gcd(48, 18) -> gcd(18, 12) -> gcd(12, 6) -> gcd(6, 0) = 6.
    println!(
        "gcd(48, 18) -> {}, lcm(48, 18) -> {}",
        gcd(48, 18),
        lcm(48, 18)
    );
    println!(
        "gcd(17, 5) -> {} (coprime), lcm(17, 5) -> {}",
        gcd(17, 5),
        lcm(17, 5)
    );
    println!("gcd(-4, -6) -> {} (always non-negative)", gcd(-4, -6));
    // Edge cases: gcd(n, 0) = |n|, gcd(0, 0) = 0, and lcm with 0 is 0.
    // There is no error path: every pair of i64 values is valid.
    println!(
        "gcd(7, 0) -> {}, gcd(0, 0) -> {}, lcm(0, 5) -> {}",
        gcd(7, 0),
        gcd(0, 0),
        lcm(0, 5)
    );
    // lcm returns u128: dividing by the gcd first and widening the type means
    // even two huge i64 values cannot overflow.
    println!("lcm(123456, 789012) -> {}", lcm(123_456, 789_012));
    println!(
        "lcm(i64::MAX, i64::MAX - 1) -> {}",
        lcm(i64::MAX, i64::MAX - 1)
    );
}
