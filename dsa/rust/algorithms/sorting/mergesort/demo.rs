//! # Merge sort demo
//!
//! A runnable tour of `merge_sort`: split in halves, sort each, merge; the
//! reversed and sorted inputs (always O(n log n)), a custom comparator, the
//! stable `merge_sort_by_key`, and the empty and one-element edge cases.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example sorting_mergesort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::sorting::mergesort::{merge_sort, merge_sort_by, merge_sort_by_key};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Merge sort ==");
    let input = [5, 2, 9, 1, 5, 6];
    // The input slice is borrowed, never changed: the sort returns a new Vec.
    println!("merge_sort({input:?}) -> {:?}", merge_sort(&input));
    // Merge sort does the same O(n log n) work whatever the input order.
    println!(
        "merge_sort([5, 4, 3, 2, 1]) -> {:?} (reversed input)",
        merge_sort(&[5, 4, 3, 2, 1])
    );
    println!(
        "merge_sort([1, 2, 3, 4, 5]) -> {:?} (already sorted)",
        merge_sort(&[1, 2, 3, 4, 5])
    );
    println!(
        "merge_sort_by(descending) -> {:?}",
        merge_sort_by(&input, |a, b| b.cmp(a))
    );
    // Stable: records with equal keys keep their input order ("b" before "a").
    let records = [(2, "b"), (1, "z"), (2, "a")];
    println!(
        "merge_sort_by_key({records:?}, key .0) -> {:?}",
        merge_sort_by_key(&records, |r| r.0)
    );
    // Edge cases: nothing to sort. There is no error path: every input is valid.
    let empty: [i32; 0] = [];
    println!(
        "merge_sort([]) -> {:?}, merge_sort([42]) -> {:?}",
        merge_sort(&empty),
        merge_sort(&[42])
    );
}
