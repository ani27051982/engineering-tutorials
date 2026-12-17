//! # Closest pair of points demo
//!
//! A runnable tour of `closest_pair`: the smallest squared distance between
//! two points, found by splitting the points at the median x, solving each
//! half and checking a narrow strip across the split; a small set, a pair
//! that straddles the split, duplicate points (distance 0), and fewer than
//! two points, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example divideandconquer_closestpair
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::divideandconquer::closestpair::closest_pair;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Closest pair of points ==");
    // The answer is the squared distance, so it stays an exact integer.
    println!(
        "closest_pair([(0, 0), (3, 4), (10, 10)]) -> {:?} (3^2 + 4^2)",
        closest_pair(&[(0, 0), (3, 4), (10, 10)])
    );
    let points = [(2, 3), (12, 30), (40, 50), (5, 1), (12, 10), (3, 4)];
    println!("closest_pair({points:?}) -> {:?}", closest_pair(&points));
    // Split at the median x: left {0, 10, 19}, right {21, 30, 40}. Each half's
    // best is 9^2 = 81, but 19 and 21 sit on opposite sides: the strip check finds 4.
    let straddle = [(0, 0), (10, 0), (19, 0), (21, 0), (30, 0), (40, 0)];
    println!(
        "closest_pair({straddle:?}) -> {:?}",
        closest_pair(&straddle)
    );
    println!(
        "closest_pair([(1, 1), (5, 5), (1, 1)]) -> {:?} (duplicate point)",
        closest_pair(&[(1, 1), (5, 5), (1, 1)])
    );
    match closest_pair(&[(0, 0)]) {
        Ok(d) => println!("closest_pair([(0, 0)]) -> {d}"),
        Err(e) => println!("closest_pair([(0, 0)]) -> error: {e}"),
    }
}
