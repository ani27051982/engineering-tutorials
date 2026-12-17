//! # Heap sort demo
//!
//! A runnable tour of `heap_sort`: build a max-heap in place, then move the
//! maximum to the end n times, on reversed and sorted inputs (always O(n
//! log n), O(1) extra space), duplicates, strings, and the empty and
//! one-element edge cases.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example sorting_heapsort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::sorting::heapsort::heap_sort;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Heap sort ==");
    let input = [5, 2, 9, 1, 5, 6];
    // The input slice is borrowed, never changed: the sort returns a new Vec.
    println!("heap_sort({input:?}) -> {:?}", heap_sort(&input));
    println!("input afterwards -> {input:?}");
    // Heap sort does O(n log n) work whatever the input order, with no extra buffer.
    println!(
        "heap_sort([5, 4, 3, 2, 1]) -> {:?} (reversed input)",
        heap_sort(&[5, 4, 3, 2, 1])
    );
    println!(
        "heap_sort([1, 2, 3, 4, 5]) -> {:?} (already sorted)",
        heap_sort(&[1, 2, 3, 4, 5])
    );
    println!(
        "heap_sort([-3, 0, -3, 7]) -> {:?} (negatives, duplicates)",
        heap_sort(&[-3, 0, -3, 7])
    );
    println!(
        "heap_sort([\"pear\", \"apple\", \"fig\"]) -> {:?} (any Ord type)",
        heap_sort(&["pear", "apple", "fig"])
    );
    // Edge cases: nothing to sort. There is no error path: every input is valid.
    let empty: [i32; 0] = [];
    println!(
        "heap_sort([]) -> {:?}, heap_sort([42]) -> {:?}",
        heap_sort(&empty),
        heap_sort(&[42])
    );
}
