//! # Quick sort demo
//!
//! A runnable tour of `quick_sort`: partition around a pivot and recurse
//! into the smaller side first, on reversed and sorted inputs, duplicates,
//! strings, a long sorted input (which once overflowed the stack), and the
//! empty and one-element edge cases.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example sorting_quicksort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::sorting::quicksort::quick_sort;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Quick sort ==");
    let input = [5, 2, 9, 1, 5, 6];
    // The input slice is borrowed, never changed: the sort returns a new Vec.
    println!("quick_sort({input:?}) -> {:?}", quick_sort(&input));
    println!("input afterwards -> {input:?}");
    // Sorted input is the classic bad case for a naive pivot; the lesson guards against it.
    println!(
        "quick_sort([5, 4, 3, 2, 1]) -> {:?} (reversed input)",
        quick_sort(&[5, 4, 3, 2, 1])
    );
    println!(
        "quick_sort([1, 2, 3, 4, 5]) -> {:?} (already sorted)",
        quick_sort(&[1, 2, 3, 4, 5])
    );
    println!(
        "quick_sort([-3, 0, -3, 7]) -> {:?} (negatives, duplicates)",
        quick_sort(&[-3, 0, -3, 7])
    );
    println!(
        "quick_sort([\"pear\", \"apple\", \"fig\"]) -> {:?} (any Ord type)",
        quick_sort(&["pear", "apple", "fig"])
    );
    // Edge cases: nothing to sort. There is no error path: every input is valid.
    let empty: [i32; 0] = [];
    println!(
        "quick_sort([]) -> {:?}, quick_sort([42]) -> {:?}",
        quick_sort(&empty),
        quick_sort(&[42])
    );
    // 10 000 sorted values: recursing into the smaller half keeps the stack shallow.
    let long: Vec<i32> = (0..10_000).collect();
    println!(
        "quick_sort(0..10000 already sorted) -> unchanged: {}",
        quick_sort(&long) == long
    );
}
