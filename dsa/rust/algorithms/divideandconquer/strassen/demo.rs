//! # Strassen matrix multiplication demo
//!
//! A runnable tour of the Strassen lesson: `strassen` multiplies with 7
//! recursive half-size products instead of 8, padding to a power of two,
//! and `naive_multiply` is the schoolbook check; square and non-square
//! products, and shapes that cannot be multiplied, which return errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example divideandconquer_strassen
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::divideandconquer::strassen::{naive_multiply, strassen};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Strassen matrix multiplication ==");
    let a = vec![vec![1, 2], vec![3, 4]];
    let b = vec![vec![5, 6], vec![7, 8]];
    println!("strassen({a:?}, {b:?}) -> {:?}", strassen(&a, &b));
    println!("naive_multiply(same) -> {:?}", naive_multiply(&a, &b));
    // 3x2 times 2x3: padded to 4x4 internally, the padding is cut off again.
    let tall = vec![vec![1, 0], vec![0, 1], vec![2, 3]];
    let wide = vec![vec![1, 2, 3], vec![4, 5, 6]];
    println!("strassen(3x2, 2x3) -> {:?}", strassen(&tall, &wide));
    println!(
        "agrees with naive_multiply -> {}",
        strassen(&tall, &wide) == naive_multiply(&tall, &wide)
    );
    // Error paths: inner dimensions differ, and an empty operand.
    match strassen(&a, &tall) {
        Ok(m) => println!("strassen(2x2, 3x2) -> {m:?}"),
        Err(e) => println!("strassen(2x2, 3x2) -> error: {e}"),
    }
    match strassen(&[], &b) {
        Ok(m) => println!("strassen([], b) -> {m:?}"),
        Err(e) => println!("strassen([], b) -> error: {e}"),
    }
}
