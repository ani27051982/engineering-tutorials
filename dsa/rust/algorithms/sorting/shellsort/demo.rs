//! # Shell sort demo
//!
//! A runnable tour of `shell_sort`: insertion sort over shrinking gaps, so
//! far-apart elements move early, on reversed and sorted inputs,
//! duplicates, strings, and the empty and one-element edge cases.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example sorting_shellsort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::sorting::shellsort::shell_sort;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Shell sort ==");
    let input = [5, 2, 9, 1, 5, 6];
    // The input slice is borrowed, never changed: the sort returns a new Vec.
    println!("shell_sort({input:?}) -> {:?}", shell_sort(&input));
    println!("input afterwards -> {input:?}");
    // The large gaps move far-off elements in a few steps; the final gap-1 pass is a cheap insertion sort.
    println!(
        "shell_sort([5, 4, 3, 2, 1]) -> {:?} (reversed input)",
        shell_sort(&[5, 4, 3, 2, 1])
    );
    println!(
        "shell_sort([1, 2, 3, 4, 5]) -> {:?} (already sorted)",
        shell_sort(&[1, 2, 3, 4, 5])
    );
    println!(
        "shell_sort([-3, 0, -3, 7]) -> {:?} (negatives, duplicates)",
        shell_sort(&[-3, 0, -3, 7])
    );
    println!(
        "shell_sort([\"pear\", \"apple\", \"fig\"]) -> {:?} (any Ord type)",
        shell_sort(&["pear", "apple", "fig"])
    );
    // Edge cases: nothing to sort. There is no error path: every input is valid.
    let empty: [i32; 0] = [];
    println!(
        "shell_sort([]) -> {:?}, shell_sort([42]) -> {:?}",
        shell_sort(&empty),
        shell_sort(&[42])
    );
}
