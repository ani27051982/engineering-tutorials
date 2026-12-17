//! # Radix sort demo
//!
//! A runnable tour of `radix_sort`: stable digit-by-digit passes from the
//! least significant digit, on a list with negatives, the stable
//! `radix_sort_by_key`, the extreme `i64` values, and the empty and
//! one-element edge cases.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example sorting_radixsort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::sorting::radixsort::{radix_sort, radix_sort_by_key};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Radix sort ==");
    let input = [170, -45, 75, -90, 802, 24, 2, 66];
    // Each pass is a stable counting sort on one digit; negatives are handled too.
    println!("radix_sort({input:?}) -> {:?}", radix_sort(&input));
    println!(
        "radix_sort([i64::MAX, 0, i64::MIN]) -> {:?}",
        radix_sort(&[i64::MAX, 0, i64::MIN])
    );
    // Stable: records with equal keys keep their input order ("e" before "b").
    let records = [(45, "e"), (2, "a"), (45, "b")];
    println!(
        "radix_sort_by_key({records:?}, key .0) -> {:?}",
        radix_sort_by_key(&records, |r| r.0)
    );
    // Edge cases. There is no error path: every i64 input is valid.
    println!(
        "radix_sort([]) -> {:?}, radix_sort([42]) -> {:?}",
        radix_sort(&[]),
        radix_sort(&[42])
    );
}
