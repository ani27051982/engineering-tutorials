//! # Insertion sort demo
//!
//! A runnable tour of `insertion_sort`: growing a sorted prefix one element
//! at a time, the reversed (worst) and already sorted (best, O(n)) inputs,
//! a custom comparator, the stable `insertion_sort_by_key`, and the empty
//! and one-element edge cases.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example sorting_insertionsort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::sorting::insertionsort::{
    insertion_sort, insertion_sort_by, insertion_sort_by_key,
};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Insertion sort ==");
    let input = [5, 2, 9, 1, 5, 6];
    // The input slice is borrowed, never changed: the sort returns a new Vec.
    println!("insertion_sort({input:?}) -> {:?}", insertion_sort(&input));
    // Each new element shifts left past the larger ones: sorted input shifts nothing, so it is O(n).
    println!(
        "insertion_sort([5, 4, 3, 2, 1]) -> {:?} (reversed input)",
        insertion_sort(&[5, 4, 3, 2, 1])
    );
    println!(
        "insertion_sort([1, 2, 3, 4, 5]) -> {:?} (already sorted)",
        insertion_sort(&[1, 2, 3, 4, 5])
    );
    println!(
        "insertion_sort_by(descending) -> {:?}",
        insertion_sort_by(&input, |a, b| b.cmp(a))
    );
    // Stable: records with equal keys keep their input order ("b" before "a").
    let records = [(2, "b"), (1, "z"), (2, "a")];
    println!(
        "insertion_sort_by_key({records:?}, key .0) -> {:?}",
        insertion_sort_by_key(&records, |r| r.0)
    );
    // Edge cases: nothing to sort. There is no error path: every input is valid.
    let empty: [i32; 0] = [];
    println!(
        "insertion_sort([]) -> {:?}, insertion_sort([42]) -> {:?}",
        insertion_sort(&empty),
        insertion_sort(&[42])
    );
}
