//! # Fibonacci (dynamic programming) demo
//!
//! A runnable tour of the Fibonacci lesson: top-down `fibonacci_memo`
//! (recursion plus a cache) and bottom-up `fibonacci_bottom_up` (two
//! rolling variables) agree, the base cases, the largest value that fits in
//! a `u64` (n = 93), and n = 94, which overflows and returns `None`.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example dynamicprogramming_fibonacci
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::dynamicprogramming::fibonacci::{
    fibonacci, fibonacci_bottom_up, fibonacci_memo, MAX_FIBONACCI_N,
};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Fibonacci ==");
    let first: Vec<u64> = (0..=10).filter_map(fibonacci).collect();
    println!("fibonacci(0..=10) -> {first:?}");
    // Plain recursion recomputes the same values exponentially often; the
    // cache (memo) and the table (bottom-up) compute each value once: O(n).
    println!("fibonacci_memo(50) -> {:?}", fibonacci_memo(50));
    println!("fibonacci_bottom_up(50) -> {:?}", fibonacci_bottom_up(50));
    println!(
        "fibonacci_memo(70) == fibonacci_bottom_up(70) -> {}",
        fibonacci_memo(70) == fibonacci_bottom_up(70)
    );
    // Edge cases: the base cases and the largest n whose value fits in u64.
    println!(
        "fibonacci(0) -> {:?}, fibonacci(1) -> {:?}",
        fibonacci(0),
        fibonacci(1)
    );
    println!(
        "fibonacci({MAX_FIBONACCI_N}) -> {:?}",
        fibonacci(MAX_FIBONACCI_N)
    );
    // Error path: F(94) does not fit in u64, so the answer is None, not a wrapped number.
    match fibonacci(94) {
        Some(f) => println!("fibonacci(94) -> {f}"),
        None => println!("fibonacci(94) -> None (overflow: larger than u64::MAX)"),
    }
}
