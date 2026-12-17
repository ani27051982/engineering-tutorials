//! # Maximum sum subarray of size k demo
//!
//! A runnable tour of `max_sum_subarray`: slide a window of k values along
//! the list, adding the value that enters and subtracting the one that
//! leaves, O(n) instead of O(n·k); several window sizes, negative values, a
//! window as long as the list, and window sizes 0 and too large, which
//! return errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example slidingwindow_maxsumsubarray
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::slidingwindow::maxsumsubarray::max_sum_subarray;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Maximum sum subarray of size k ==");
    let nums = [2, 1, 5, 1, 3, 2];
    println!("nums -> {nums:?}");
    // k = 3: windows sum to 8, 7, 9, 6; the best is [5, 1, 3] = 9.
    for k in [1, 2, 3] {
        println!(
            "max_sum_subarray(nums, {k}) -> {:?}",
            max_sum_subarray(&nums, k)
        );
    }
    println!(
        "max_sum_subarray([-3, -1, -2], 2) -> {:?} (all negative)",
        max_sum_subarray(&[-3, -1, -2], 2)
    );
    println!(
        "max_sum_subarray(nums, 6) -> {:?} (the whole list)",
        max_sum_subarray(&nums, 6)
    );
    for k in [0, 7] {
        match max_sum_subarray(&nums, k) {
            Ok(sum) => println!("max_sum_subarray(nums, {k}) -> {sum}"),
            Err(e) => println!("max_sum_subarray(nums, {k}) -> error: {e}"),
        }
    }
}
