//! # Selection sort demo
//!
//! A runnable tour of `selection_sort`: repeatedly picking the minimum of
//! the unsorted part, on reversed and sorted inputs (always O(n²)
//! comparisons but at most n-1 swaps), duplicates and negatives, strings,
//! and the empty and one-element edge cases.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example sorting_selectionsort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::sorting::selectionsort::selection_sort;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Selection sort ==");
    let input = [5, 2, 9, 1, 5, 6];
    // The input slice is borrowed, never changed: the sort returns a new Vec.
    println!("selection_sort({input:?}) -> {:?}", selection_sort(&input));
    println!("input afterwards -> {input:?}");
    // Selection sort scans the whole unsorted part every time: O(n^2) even for sorted input.
    println!(
        "selection_sort([5, 4, 3, 2, 1]) -> {:?} (reversed input)",
        selection_sort(&[5, 4, 3, 2, 1])
    );
    println!(
        "selection_sort([1, 2, 3, 4, 5]) -> {:?} (already sorted)",
        selection_sort(&[1, 2, 3, 4, 5])
    );
    println!(
        "selection_sort([-3, 0, -3, 7]) -> {:?} (negatives, duplicates)",
        selection_sort(&[-3, 0, -3, 7])
    );
    println!(
        "selection_sort([\"pear\", \"apple\", \"fig\"]) -> {:?} (any Ord type)",
        selection_sort(&["pear", "apple", "fig"])
    );
    // Edge cases: nothing to sort. There is no error path: every input is valid.
    let empty: [i32; 0] = [];
    println!(
        "selection_sort([]) -> {:?}, selection_sort([42]) -> {:?}",
        selection_sort(&empty),
        selection_sort(&[42])
    );
}
