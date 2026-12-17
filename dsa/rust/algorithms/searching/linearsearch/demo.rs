//! # Linear search demo
//!
//! A runnable tour of `linear_search`: scan from the front and stop at the
//! first match, on unsorted input, a repeated value (first index wins),
//! strings, a missing value and an empty slice.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example searching_linearsearch
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::searching::linearsearch::linear_search;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Linear search ==");
    let items = [7, 3, 9, 3, 5];
    // Works on unsorted data: it simply checks every element in turn.
    println!(
        "linear_search({items:?}, 9) -> {:?}",
        linear_search(&items, &9)
    );
    println!(
        "linear_search({items:?}, 3) -> {:?} (first of two matches)",
        linear_search(&items, &3)
    );
    println!(
        "linear_search([\"ant\", \"bee\"], \"bee\") -> {:?}",
        linear_search(&["ant", "bee"], &"bee")
    );
    // "Not found" is None, never -1. There is no error path: every input is valid.
    println!(
        "linear_search({items:?}, 4) -> {:?}",
        linear_search(&items, &4)
    );
    let empty: [i32; 0] = [];
    println!("linear_search([], 1) -> {:?}", linear_search(&empty, &1));
}
