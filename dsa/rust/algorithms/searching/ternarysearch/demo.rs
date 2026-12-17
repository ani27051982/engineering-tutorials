//! # Ternary search demo
//!
//! A runnable tour of `ternary_search`: find the peak of a list that rises
//! then falls by discarding a third of the range each step; on a
//! rise-then-fall list, purely rising and falling lists, one element, and
//! an empty list, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example searching_ternarysearch
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::searching::ternarysearch::ternary_search;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Ternary search (peak of a unimodal list) ==");
    let hill = [1, 3, 5, 7, 6, 2];
    // Compare the values at the two third-points: the peak is not in the lower third.
    println!(
        "ternary_search({hill:?}) -> {:?} (index of the peak 7)",
        ternary_search(&hill)
    );
    println!(
        "ternary_search([1, 2, 3, 4]) -> {:?} (rising: peak at the end)",
        ternary_search(&[1, 2, 3, 4])
    );
    println!(
        "ternary_search([9, 4, 1]) -> {:?} (falling: peak at the start)",
        ternary_search(&[9, 4, 1])
    );
    println!("ternary_search([42]) -> {:?}", ternary_search(&[42]));
    // Error path: an empty list has no peak.
    match ternary_search::<i32>(&[]) {
        Ok(i) => println!("ternary_search([]) -> {i}"),
        Err(e) => println!("ternary_search([]) -> error: {e}"),
    }
}
