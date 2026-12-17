//! # Coin change demo
//!
//! A runnable tour of `coin_change`: the fewest coins that add up to an
//! amount, with unlimited coins of each value; where greedy fails, amount
//! 0, and an amount that cannot be made, which returns `None`.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example dynamicprogramming_coinchange
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::dynamicprogramming::coinchange::coin_change;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Coin change ==");
    // best[a] = 1 + min over coins c of best[a - c].
    println!(
        "coin_change([1, 2, 5], 11) -> {:?} (5 + 5 + 1)",
        coin_change(&[1, 2, 5], 11)
    );
    // Greedy takes 4 first (4 + 1 + 1 = 3 coins); the table finds 3 + 3.
    println!(
        "coin_change([1, 3, 4], 6) -> {:?}",
        coin_change(&[1, 3, 4], 6)
    );
    println!(
        "coin_change([7], 0) -> {:?} (amount 0 needs no coins)",
        coin_change(&[7], 0)
    );
    // "Impossible" is None, never -1.
    match coin_change(&[2], 3) {
        Some(n) => println!("coin_change([2], 3) -> {n}"),
        None => println!("coin_change([2], 3) -> None (odd amounts cannot be made from 2s)"),
    }
}
