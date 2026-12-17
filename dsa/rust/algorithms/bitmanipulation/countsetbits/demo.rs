//! # Count set bits demo
//!
//! A runnable tour of `count_set_bits`: Kernighan's trick `n & (n - 1)`
//! clears the lowest set bit, so the loop runs once per 1 bit; several
//! values with their binary form, zero, the largest allowed value, and
//! values outside 0..2^31, which return errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example bitmanipulation_countsetbits
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::bitmanipulation::countsetbits::count_set_bits;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Count set bits ==");
    for n in [0b1011_0100, 7, 8, 255] {
        println!("count_set_bits({n} = {n:#b}) -> {:?}", count_set_bits(n));
    }
    // Edge cases: no bits at all, and 31 ones.
    println!("count_set_bits(0) -> {:?}", count_set_bits(0));
    println!(
        "count_set_bits(2^31 - 1) -> {:?}",
        count_set_bits((1 << 31) - 1)
    );
    for n in [-1, 1 << 31] {
        match count_set_bits(n) {
            Ok(bits) => println!("count_set_bits({n}) -> {bits}"),
            Err(e) => println!("count_set_bits({n}) -> error: {e}"),
        }
    }
}
