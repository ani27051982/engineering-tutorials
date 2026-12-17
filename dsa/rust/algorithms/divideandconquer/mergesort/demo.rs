//! # Merge sort with inversion count demo
//!
//! A runnable tour of `merge_sort_count_inversions`: while merging two
//! sorted halves, every time an element of the right half is taken first it
//! jumps over all the elements left in the left half, and those are
//! inversions; a small list, sorted and reversed lists (0 and n(n-1)/2
//! inversions), duplicates, and the empty list.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example divideandconquer_mergesort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::divideandconquer::mergesort::merge_sort_count_inversions;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Merge sort counting inversions ==");
    let result = merge_sort_count_inversions(&[2, 4, 1, 3, 5]);
    // The inversions are the out-of-order pairs (2,1), (4,1) and (4,3).
    println!(
        "merge_sort_count_inversions([2, 4, 1, 3, 5]) -> sorted {:?}, inversions {}",
        result.sorted, result.inversions
    );
    println!(
        "[1, 2, 3, 4, 5] -> inversions {} (sorted)",
        merge_sort_count_inversions(&[1, 2, 3, 4, 5]).inversions
    );
    println!(
        "[5, 4, 3, 2, 1] -> inversions {} (reversed: 5*4/2)",
        merge_sort_count_inversions(&[5, 4, 3, 2, 1]).inversions
    );
    // Equal values are not inversions: only strictly greater-before-smaller counts.
    println!(
        "[2, 2, 1] -> inversions {}",
        merge_sort_count_inversions(&[2, 2, 1]).inversions
    );
    // Edge case. There is no error path: every list is valid.
    println!("[] -> {:?}", merge_sort_count_inversions(&[]));
}
