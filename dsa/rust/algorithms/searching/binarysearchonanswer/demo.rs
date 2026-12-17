//! # Binary search on the answer demo
//!
//! A runnable tour of binary search over a range of possible answers rather
//! than over an array: `ship_within_days` (smallest ship capacity),
//! `min_eating_speed` (smallest eating speed) and `integer_sqrt`, with
//! their edge cases and an impossible request, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example searching_binarysearchonanswer
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::searching::binarysearchonanswer::{
    integer_sqrt, min_eating_speed, ship_within_days,
};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Binary search on the answer ==");
    // "Can we finish with capacity c?" is false, ..., false, true, ..., true,
    // so binary search finds the first c where it turns true.
    let weights = [1, 2, 3, 4, 5, 6, 7, 8, 9, 10];
    println!(
        "ship_within_days({weights:?}, 5) -> {:?}",
        ship_within_days(&weights, 5)
    );
    println!(
        "ship_within_days({weights:?}, 1) -> {:?} (one day: the total)",
        ship_within_days(&weights, 1)
    );
    println!(
        "ship_within_days({weights:?}, 10) -> {:?} (one package a day: the heaviest)",
        ship_within_days(&weights, 10)
    );
    let piles = [3, 6, 7, 11];
    println!(
        "min_eating_speed({piles:?}, 8 hours) -> {:?}",
        min_eating_speed(&piles, 8)
    );
    println!(
        "integer_sqrt(15) -> {}, integer_sqrt(16) -> {}",
        integer_sqrt(15),
        integer_sqrt(16)
    );
    println!(
        "integer_sqrt(u64::MAX) -> {} (no overflow)",
        integer_sqrt(u64::MAX)
    );
    // Error paths: zero days, and fewer hours than piles (one pile per hour at most).
    match ship_within_days(&weights, 0) {
        Ok(c) => println!("ship_within_days(.., 0) -> {c}"),
        Err(e) => println!("ship_within_days(.., 0) -> error: {e}"),
    }
    match min_eating_speed(&[3, 3], 1) {
        Ok(k) => println!("min_eating_speed([3, 3], 1) -> {k}"),
        Err(e) => println!("min_eating_speed([3, 3], 1) -> error: {e}"),
    }
}
