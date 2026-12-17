//! # Single number demo
//!
//! A runnable tour of `single_number`: when every value appears twice
//! except one, XOR-ing them all cancels the pairs (x ^ x = 0) and leaves
//! the single value; small lists, negatives, a one-element list, and an
//! empty list, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example bitmanipulation_singlenumber
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::bitmanipulation::singlenumber::single_number;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Single number ==");
    // 4 ^ 1 ^ 2 ^ 1 ^ 2 = 4 ^ (1 ^ 1) ^ (2 ^ 2) = 4 ^ 0 ^ 0 = 4.
    println!(
        "single_number([4, 1, 2, 1, 2]) -> {:?}",
        single_number(&[4, 1, 2, 1, 2])
    );
    println!(
        "single_number([2, 2, 1]) -> {:?}",
        single_number(&[2, 2, 1])
    );
    println!(
        "single_number([-3, 5, 5]) -> {:?} (negatives work too)",
        single_number(&[-3, 5, 5])
    );
    println!("single_number([42]) -> {:?}", single_number(&[42]));
    match single_number(&[]) {
        Ok(v) => println!("single_number([]) -> {v}"),
        Err(e) => println!("single_number([]) -> error: {e}"),
    }
}
