//! # Bubble sort demo
//!
//! A runnable tour of `bubble_sort`: adjacent swaps on a small list, the
//! reversed (worst) and already sorted (best, one pass) inputs, a custom
//! comparator, the stable `bubble_sort_by_key`, and the empty and
//! one-element edge cases.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example sorting_bubblesort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::sorting::bubblesort::{bubble_sort, bubble_sort_by, bubble_sort_by_key};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Bubble sort ==");
    let input = [5, 2, 9, 1, 5, 6];
    // The input slice is borrowed, never changed: the sort returns a new Vec.
    println!("bubble_sort({input:?}) -> {:?}", bubble_sort(&input));
    // Sorted input stops after one pass with no swaps: the early exit makes the best case O(n).
    println!(
        "bubble_sort([5, 4, 3, 2, 1]) -> {:?} (reversed input)",
        bubble_sort(&[5, 4, 3, 2, 1])
    );
    println!(
        "bubble_sort([1, 2, 3, 4, 5]) -> {:?} (already sorted)",
        bubble_sort(&[1, 2, 3, 4, 5])
    );
    println!(
        "bubble_sort_by(descending) -> {:?}",
        bubble_sort_by(&input, |a, b| b.cmp(a))
    );
    // Stable: records with equal keys keep their input order ("b" before "a").
    let records = [(2, "b"), (1, "z"), (2, "a")];
    println!(
        "bubble_sort_by_key({records:?}, key .0) -> {:?}",
        bubble_sort_by_key(&records, |r| r.0)
    );
    // Edge cases: nothing to sort. There is no error path: every input is valid.
    let empty: [i32; 0] = [];
    println!(
        "bubble_sort([]) -> {:?}, bubble_sort([42]) -> {:?}",
        bubble_sort(&empty),
        bubble_sort(&[42])
    );
}
