//! # Three sum demo
//!
//! A runnable tour of `three_sum`: sort, fix the first value, then close in
//! on the other two with a pair of pointers, skipping repeats so each
//! triple appears once; the classic example, a non-zero target, many zeros,
//! no triple, and lists too short.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example twopointers_threesum
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::twopointers::threesum::three_sum;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Three sum ==");
    let nums = [-1, 0, 1, 2, -1, -4];
    // Sorted: [-4, -1, -1, 0, 1, 2]; the two -1s must not give the same triple twice.
    println!("three_sum({nums:?}, 0) -> {:?}", three_sum(&nums, 0));
    println!(
        "three_sum([1, 2, 3, 4, 5], 9) -> {:?}",
        three_sum(&[1, 2, 3, 4, 5], 9)
    );
    println!(
        "three_sum([0, 0, 0, 0], 0) -> {:?} (one triple, not four)",
        three_sum(&[0, 0, 0, 0], 0)
    );
    // No triple is an empty list. There is no error path: every input is valid.
    println!(
        "three_sum([1, 2, 3], 100) -> {:?}",
        three_sum(&[1, 2, 3], 100)
    );
    println!("three_sum([1, 2], 3) -> {:?}", three_sum(&[1, 2], 3));
}
