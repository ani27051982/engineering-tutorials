//! # Exponential search demo
//!
//! A runnable tour of `exponential_search`: double the bound (1, 2, 4, 8,
//! ...) until it passes the target, then binary search that range; on a
//! sorted list, targets near the front and the back, a missing value and an
//! empty slice.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example searching_exponentialsearch
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::searching::exponentialsearch::exponential_search;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Exponential search ==");
    let items: Vec<i32> = (0..17).map(|x| x * 2).collect();
    println!("items -> {items:?}");
    // A target near the front is found after only a few doublings.
    println!(
        "exponential_search(items, 4) -> {:?}",
        exponential_search(&items, &4)
    );
    println!(
        "exponential_search(items, 32) -> {:?} (the last element)",
        exponential_search(&items, &32)
    );
    println!(
        "exponential_search(items, 0) -> {:?}",
        exponential_search(&items, &0)
    );
    // Missing values are None. There is no error path: every input is valid.
    println!(
        "exponential_search(items, 7) -> {:?}",
        exponential_search(&items, &7)
    );
    let empty: [i32; 0] = [];
    println!(
        "exponential_search([], 1) -> {:?}",
        exponential_search(&empty, &1)
    );
}
