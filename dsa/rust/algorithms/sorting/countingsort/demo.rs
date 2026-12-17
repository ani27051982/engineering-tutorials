//! # Counting sort demo
//!
//! A runnable tour of `counting_sort`: count each value, then write the
//! values back in order, on a list with negatives and duplicates, the
//! stable `counting_sort_by_key`, the empty edge case, and a value range
//! too large to count, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example sorting_countingsort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::sorting::countingsort::{counting_sort, counting_sort_by_key};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Counting sort ==");
    let input = [4, -1, 3, 4, 0, -1, 2];
    // The count table spans min..=max, so negatives just shift the offset.
    println!("counting_sort({input:?}) -> {:?}", counting_sort(&input));
    println!(
        "counting_sort([7, 7, 7]) -> {:?}",
        counting_sort(&[7, 7, 7])
    );
    // Stable: records with equal keys keep their input order ("b" before "a").
    let records = [(2, "b"), (1, "z"), (2, "a")];
    println!(
        "counting_sort_by_key({records:?}, key .0) -> {:?}",
        counting_sort_by_key(&records, |r| r.0)
    );
    println!("counting_sort([]) -> {:?}", counting_sort(&[]));
    // Error path: the table would need max - min + 1 slots, far over the limit.
    match counting_sort(&[0, 1_000_000_000]) {
        Ok(sorted) => println!("counting_sort([0, 1000000000]) -> {sorted:?}"),
        Err(e) => println!("counting_sort([0, 1000000000]) -> error: {e}"),
    }
}
