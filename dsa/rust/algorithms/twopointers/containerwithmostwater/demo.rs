//! # Container with most water demo
//!
//! A runnable tour of `max_area`: start with the widest container and
//! always move the shorter wall inwards, since moving the taller one can
//! never help; the classic example, equal heights, a rising list, and lists
//! too short to hold water.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example twopointers_containerwithmostwater
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::twopointers::containerwithmostwater::max_area;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Container with most water ==");
    let heights = [1, 8, 6, 2, 5, 4, 8, 3, 7];
    // Walls 8 (index 1) and 7 (index 8): width 7 x height 7 = 49.
    println!("max_area({heights:?}) -> {}", max_area(&heights));
    println!(
        "max_area([4, 4, 4, 4]) -> {} (the widest pair)",
        max_area(&[4, 4, 4, 4])
    );
    println!(
        "max_area([1, 2, 3, 4, 5]) -> {}",
        max_area(&[1, 2, 3, 4, 5])
    );
    // Edge cases: one wall or none holds no water. There is no error path.
    println!(
        "max_area([5]) -> {}, max_area([]) -> {}",
        max_area(&[5]),
        max_area(&[])
    );
}
