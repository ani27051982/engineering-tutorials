//! # Pair sum demo
//!
//! A runnable tour of `pair_sum`: on a sorted list, move the left pointer
//! up when the sum is too small and the right pointer down when it is too
//! large; a pair found, a pair using duplicates, negatives, no pair
//! (`None`), and lists too short to hold a pair.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example twopointers_pairsum
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::twopointers::pairsum::pair_sum;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Pair sum (sorted input) ==");
    let sorted = [1, 2, 4, 7, 11, 15];
    println!("sorted -> {sorted:?}");
    // Each step discards one value for good, so the walk is O(n).
    println!(
        "pair_sum(sorted, 15) -> {:?} (indexes of 4 and 11)",
        pair_sum(&sorted, 15)
    );
    println!("pair_sum(sorted, 3) -> {:?}", pair_sum(&sorted, 3));
    println!(
        "pair_sum([-5, -1, 0, 3, 3], 6) -> {:?} (duplicates)",
        pair_sum(&[-5, -1, 0, 3, 3], 6)
    );
    println!(
        "pair_sum([-5, -1, 0, 3, 3], -6) -> {:?} (negatives)",
        pair_sum(&[-5, -1, 0, 3, 3], -6)
    );
    // No pair is None. There is no error path: every input is valid.
    println!("pair_sum(sorted, 100) -> {:?}", pair_sum(&sorted, 100));
    println!(
        "pair_sum([5], 10) -> {:?}, pair_sum([], 0) -> {:?}",
        pair_sum(&[5], 10),
        pair_sum(&[], 0)
    );
}
