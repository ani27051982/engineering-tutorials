//! # Longest increasing subsequence demo
//!
//! A runnable tour of the LIS lesson: `lis_length` in O(n log n) with
//! patience-sorting "tails", and `lis_sequence`, which returns one longest
//! strictly increasing subsequence; with equal values (strict means they do
//! not count twice), a decreasing list and an empty list.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example dynamicprogramming_longestincreasingsubsequence
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::dynamicprogramming::longestincreasingsubsequence::{lis_length, lis_sequence};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Longest increasing subsequence ==");
    let nums = [10, 9, 2, 5, 3, 7, 101, 18];
    // tails[k] = smallest last value of an increasing run of length k + 1.
    println!("lis_length({nums:?}) -> {}", lis_length(&nums));
    println!("lis_sequence({nums:?}) -> {:?}", lis_sequence(&nums));
    // Strictly increasing: equal values cannot both be in the subsequence.
    println!("lis_length([7, 7, 7, 7]) -> {}", lis_length(&[7, 7, 7, 7]));
    println!(
        "lis_sequence([5, 4, 3, 2]) -> {:?} (decreasing)",
        lis_sequence(&[5, 4, 3, 2])
    );
    // Edge case. There is no error path: every list is valid.
    println!(
        "lis_length([]) -> {}, lis_sequence([]) -> {:?}",
        lis_length(&[]),
        lis_sequence(&[])
    );
}
