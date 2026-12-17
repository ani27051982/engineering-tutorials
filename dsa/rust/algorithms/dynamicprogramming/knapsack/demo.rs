//! # 0/1 knapsack demo
//!
//! A runnable tour of `knapsack`: the best total value of items that fit in
//! a capacity when each item is taken whole or not at all, with a one-row
//! table filled right to left; a classic example, capacity 0, an item too
//! heavy to fit, and weights and values of different lengths, which returns
//! an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example dynamicprogramming_knapsack
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::dynamicprogramming::knapsack::knapsack;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== 0/1 knapsack ==");
    let weights = [1, 3, 4, 5];
    let values = [1, 4, 5, 7];
    println!("weights {weights:?}, values {values:?}");
    // Best for capacity 7: items of weight 3 and 4 (values 4 + 5 = 9).
    println!(
        "knapsack(capacity 7) -> {:?}",
        knapsack(&weights, &values, 7)
    );
    println!(
        "knapsack(capacity 5) -> {:?}",
        knapsack(&weights, &values, 5)
    );
    // Edge cases: nothing fits.
    println!(
        "knapsack(capacity 0) -> {:?}",
        knapsack(&weights, &values, 0)
    );
    println!(
        "knapsack([10], [100], capacity 9) -> {:?} (too heavy)",
        knapsack(&[10], &[100], 9)
    );
    // Error path: every weight needs a value.
    match knapsack(&[1, 2], &[3], 5) {
        Ok(best) => println!("knapsack([1, 2], [3], 5) -> {best}"),
        Err(e) => println!("knapsack([1, 2], [3], 5) -> error: {e}"),
    }
}
