//! # Subsets demo
//!
//! A runnable tour of `subsets`: the power set built by backtracking
//! (include the next item or move on), in the order the recursion emits
//! them; two and three items (2^n subsets), letters, and the empty input,
//! whose only subset is the empty set.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example backtracking_subsets
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::backtracking::subsets::subsets;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Subsets ==");
    // go(start): emit the current set, then try adding each later item.
    println!("subsets([1, 2]) -> {:?}", subsets(&[1, 2]));
    println!("subsets([1, 2, 3]) -> {:?}", subsets(&[1, 2, 3]));
    println!(
        "subsets([a, b, c, d]).len() -> {} (2^4)",
        subsets(&['a', 'b', 'c', 'd']).len()
    );
    // Edge case. There is no error path: every input is valid.
    let none: [i32; 0] = [];
    println!("subsets([]) -> {:?}", subsets(&none));
}
