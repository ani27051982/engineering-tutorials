//! # Binary search demo
//!
//! A runnable tour of the binary search lesson: `lower_bound` (first
//! position not less than the target), `binary_search` (the first matching
//! index, or `None`), and `search_rotated` on a rotated sorted array, with
//! duplicates, missing targets and an empty slice.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example searching_binarysearch
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::searching::binarysearch::{binary_search, lower_bound, search_rotated};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Binary search ==");
    let items = [1, 3, 3, 3, 5, 8, 13];
    // Each step halves [lo, hi): O(log n). The input must be sorted.
    println!(
        "binary_search({items:?}, 8) -> {:?}",
        binary_search(&items, &8)
    );
    println!(
        "binary_search({items:?}, 3) -> {:?} (the first of the 3s)",
        binary_search(&items, &3)
    );
    println!(
        "binary_search({items:?}, 4) -> {:?}",
        binary_search(&items, &4)
    );
    // lower_bound is the insertion point that keeps the slice sorted.
    println!("lower_bound({items:?}, 4) -> {}", lower_bound(&items, &4));
    println!(
        "lower_bound({items:?}, 99) -> {} (past the end)",
        lower_bound(&items, &99)
    );
    let rotated = [4, 5, 6, 7, 0, 1, 2];
    // One half of a rotated array is always sorted: search that half or the other.
    println!(
        "search_rotated({rotated:?}, 0) -> {:?}",
        search_rotated(&rotated, &0)
    );
    println!(
        "search_rotated({rotated:?}, 3) -> {:?}",
        search_rotated(&rotated, &3)
    );
    // Edge case. There is no error path: a missing target is None.
    let empty: [i32; 0] = [];
    println!(
        "binary_search([], 1) -> {:?}, lower_bound([], 1) -> {}",
        binary_search(&empty, &1),
        lower_bound(&empty, &1)
    );
}
