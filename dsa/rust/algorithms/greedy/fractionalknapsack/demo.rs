//! # Fractional knapsack demo
//!
//! A runnable tour of `fractional_knapsack`: when items can be split,
//! taking them in order of value per unit of weight is optimal; a classic
//! example where the last item is taken in part, a capacity that fits
//! everything, capacity 0, and invalid input, which returns errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example greedy_fractionalknapsack
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::greedy::fractionalknapsack::fractional_knapsack;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Fractional knapsack ==");
    let weights = [10, 20, 30];
    let values = [60, 100, 120];
    println!("weights {weights:?}, values {values:?} (value per kg 6, 5, 4)");
    // Take items 0 and 1 whole (30 kg, 160), then 20/30 of item 2 (80): 240.
    println!(
        "fractional_knapsack(capacity 50) -> {:?}",
        fractional_knapsack(&weights, &values, 50)
    );
    println!(
        "fractional_knapsack(capacity 100) -> {:?} (everything fits)",
        fractional_knapsack(&weights, &values, 100)
    );
    println!(
        "fractional_knapsack(capacity 0) -> {:?}",
        fractional_knapsack(&weights, &values, 0)
    );
    // Error paths: a negative capacity and a zero weight are rejected.
    match fractional_knapsack(&weights, &values, -1) {
        Ok(best) => println!("fractional_knapsack(capacity -1) -> {best}"),
        Err(e) => println!("fractional_knapsack(capacity -1) -> error: {e}"),
    }
    match fractional_knapsack(&[0], &[5], 10) {
        Ok(best) => println!("fractional_knapsack([0], [5], 10) -> {best}"),
        Err(e) => println!("fractional_knapsack([0], [5], 10) -> error: {e}"),
    }
}
