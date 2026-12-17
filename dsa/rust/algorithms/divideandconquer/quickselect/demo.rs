//! # Quickselect demo
//!
//! A runnable tour of `quickselect`: the k-th smallest value, counting k
//! from 1, by partitioning around a pivot and recursing into one side only,
//! O(n) on average; every rank of a small list, duplicates, the median, and
//! ranks 0 and n + 1, which return errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example divideandconquer_quickselect
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::divideandconquer::quickselect::quickselect;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Quickselect ==");
    let items = [3, 2, 1, 5, 6, 4];
    println!("items -> {items:?}");
    // Unlike sorting, only the side that holds rank k is searched further.
    let ranks: Vec<i64> = (1..=items.len())
        .filter_map(|k| quickselect(&items, k).ok())
        .collect();
    println!("quickselect(items, k) for k = 1..=6 -> {ranks:?}");
    println!(
        "quickselect([7, 7, 1, 7], 3) -> {:?} (duplicates)",
        quickselect(&[7, 7, 1, 7], 3)
    );
    let odd = [9, 1, 8, 2, 7];
    println!("median of {odd:?} -> {:?}", quickselect(&odd, 3));
    for k in [0, items.len() + 1] {
        match quickselect(&items, k) {
            Ok(v) => println!("quickselect(items, {k}) -> {v}"),
            Err(e) => println!("quickselect(items, {k}) -> error: {e}"),
        }
    }
}
