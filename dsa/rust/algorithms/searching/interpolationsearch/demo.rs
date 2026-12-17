//! # Interpolation search demo
//!
//! A runnable tour of `interpolation_search`: guess the position from the
//! value (like opening a phone book near the right letter), on evenly
//! spaced data, uneven data, all-equal values, a missing value and an empty
//! slice.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example searching_interpolationsearch
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::searching::interpolationsearch::interpolation_search;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Interpolation search ==");
    // Evenly spaced values: the first guess lands on the target, O(log log n).
    let even: Vec<i64> = (0..100).map(|x| x * 3).collect();
    println!("even = [0, 3, 6, ..., 297]");
    println!(
        "interpolation_search(even, 297) -> {:?}",
        interpolation_search(&even, 297)
    );
    println!(
        "interpolation_search(even, 150) -> {:?}",
        interpolation_search(&even, 150)
    );
    println!(
        "interpolation_search(even, 100) -> {:?} (not a multiple of 3)",
        interpolation_search(&even, 100)
    );
    // Skewed values still give the right answer, just with more probes.
    let skewed = [1, 2, 4, 8, 16, 32, 64, 1024];
    println!(
        "interpolation_search({skewed:?}, 64) -> {:?}",
        interpolation_search(&skewed, 64)
    );
    // Edge cases: hi == lo values would divide by zero if not handled.
    println!(
        "interpolation_search([7, 7, 7], 7) -> {:?}",
        interpolation_search(&[7, 7, 7], 7)
    );
    println!(
        "interpolation_search([], 1) -> {:?} (no error path: missing is None)",
        interpolation_search(&[], 1)
    );
}
