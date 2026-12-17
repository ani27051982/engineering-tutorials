//! # Bitmask subsets demo
//!
//! A runnable tour of `bitmask_subsets`: every number from 0 to 2^n - 1 is
//! a subset, where bit i says whether item i is in it; two and three items,
//! the empty input, and more items than the limit, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example bitmanipulation_bitmasksubsets
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::bitmanipulation::bitmasksubsets::{bitmask_subsets, MAX_ITEMS};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Bitmask subsets ==");
    // Mask 0b101 picks items 0 and 2.
    println!("bitmask_subsets([1, 2]) -> {:?}", bitmask_subsets(&[1, 2]));
    if let Ok(subsets) = bitmask_subsets(&['a', 'b', 'c']) {
        for (mask, subset) in subsets.iter().enumerate() {
            println!("  mask {mask:03b} -> {subset:?}");
        }
    }
    let none: [i32; 0] = [];
    println!("bitmask_subsets([]) -> {:?}", bitmask_subsets(&none));
    // Error path: 2^21 subsets is more than the lesson allows.
    let too_many: Vec<usize> = (0..=MAX_ITEMS).collect();
    match bitmask_subsets(&too_many) {
        Ok(subsets) => println!(
            "bitmask_subsets({} items) -> {} subsets",
            too_many.len(),
            subsets.len()
        ),
        Err(e) => println!("bitmask_subsets({} items) -> error: {e}", too_many.len()),
    }
}
