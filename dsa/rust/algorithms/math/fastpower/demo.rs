//! # Fast modular exponentiation demo
//!
//! A runnable tour of `fast_power`: base^exp mod m in O(log exp)
//! multiplications by squaring the base and using the binary digits of the
//! exponent; small powers, a huge exponent, a negative base, the edge cases
//! exp = 0 and m = 1, and a negative exponent or bad modulus, which return
//! errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example math_fastpower
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::math::fastpower::fast_power;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Fast modular exponentiation ==");
    // 2^10 = 1024 and 1024 mod 1000 = 24; 10 = 0b1010 needs only 4 squarings.
    println!("fast_power(2, 10, 1000) -> {:?}", fast_power(2, 10, 1000));
    println!("fast_power(3, 200, 13) -> {:?}", fast_power(3, 200, 13));
    println!(
        "fast_power(7, 10^18, 1000007) -> {:?} (about 60 steps)",
        fast_power(7, 1_000_000_000_000_000_000, 1_000_007)
    );
    // The result is always in 0..m, even for a negative base.
    println!("fast_power(-2, 3, 5) -> {:?}", fast_power(-2, 3, 5));
    println!(
        "fast_power(5, 0, 7) -> {:?}, fast_power(5, 3, 1) -> {:?}",
        fast_power(5, 0, 7),
        fast_power(5, 3, 1)
    );
    match fast_power(2, -1, 7) {
        Ok(v) => println!("fast_power(2, -1, 7) -> {v}"),
        Err(e) => println!("fast_power(2, -1, 7) -> error: {e}"),
    }
    // The modulus must be in 1..=MAX_MODULUS so that products cannot overflow.
    match fast_power(2, 5, 0) {
        Ok(v) => println!("fast_power(2, 5, 0) -> {v}"),
        Err(e) => println!("fast_power(2, 5, 0) -> error: {e}"),
    }
}
