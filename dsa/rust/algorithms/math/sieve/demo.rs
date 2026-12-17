//! # Sieve of Eratosthenes demo
//!
//! A runnable tour of `sieve`: list the primes up to n by crossing out the
//! multiples of each prime, starting at its square; small limits, a count
//! up to 1000, and the edge cases 0, 1, 2 and a negative n, which give no
//! primes rather than an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example math_sieve
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::math::sieve::sieve;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Sieve of Eratosthenes ==");
    // Crossing out starts at p * p: smaller multiples were crossed out by smaller primes.
    println!("sieve(30) -> {:?}", sieve(30));
    println!("sieve(50) -> {:?}", sieve(50));
    println!("sieve(1000).len() -> {}", sieve(1000).len());
    // Edge cases: n is inclusive, and there are no primes below 2.
    // There is no error path: a negative n simply has no primes.
    println!(
        "sieve(2) -> {:?}, sieve(1) -> {:?}, sieve(0) -> {:?}, sieve(-5) -> {:?}",
        sieve(2),
        sieve(1),
        sieve(0),
        sieve(-5)
    );
}
