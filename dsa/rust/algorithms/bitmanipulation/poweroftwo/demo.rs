//! # Power of two demo
//!
//! A runnable tour of `is_power_of_two`: a power of two has exactly one 1
//! bit, so `n & (n - 1)` clears it to zero; powers and near misses, 1 (=
//! 2^0), and zero and negative numbers, which are never powers of two.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example bitmanipulation_poweroftwo
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::bitmanipulation::poweroftwo::is_power_of_two;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Power of two ==");
    // 1024 = 0b100_0000_0000 and 1023 = 0b011_1111_1111 share no bits.
    for n in [1, 2, 64, 1024, 1 << 62] {
        println!("is_power_of_two({n}) -> {}", is_power_of_two(n));
    }
    for n in [3, 6, 1023, 1000] {
        println!("is_power_of_two({n}) -> {}", is_power_of_two(n));
    }
    // Edge cases: 0 has no 1 bit, and negatives are excluded (n > 0 is checked first).
    // There is no error path: every i64 is a valid question.
    println!(
        "is_power_of_two(0) -> {}, is_power_of_two(-8) -> {}",
        is_power_of_two(0),
        is_power_of_two(-8)
    );
}
