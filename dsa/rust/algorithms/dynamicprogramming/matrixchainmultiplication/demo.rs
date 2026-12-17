//! # Matrix chain multiplication demo
//!
//! A runnable tour of `matrix_chain`: the cheapest way to parenthesise a
//! product of matrices, found by interval dynamic programming over every
//! split point; two classic chains, a single matrix, and invalid dimension
//! lists, which return errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example dynamicprogramming_matrixchainmultiplication
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::dynamicprogramming::matrixchainmultiplication::matrix_chain;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Matrix chain multiplication ==");
    // dims [10, 30, 5, 60] means A1 is 10x30, A2 is 30x5, A3 is 5x60.
    // (A1A2)A3 costs 10*30*5 + 10*5*60 = 4500; A1(A2A3) costs 27000.
    for dims in [vec![10, 30, 5, 60], vec![40, 20, 30, 10, 30]] {
        match matrix_chain(&dims) {
            Ok(best) => println!(
                "matrix_chain({dims:?}) -> cost {}, order {}",
                best.cost, best.parenthesization
            ),
            Err(e) => println!("matrix_chain({dims:?}) -> error: {e}"),
        }
    }
    // Edge case: one matrix needs no multiplication at all.
    println!("matrix_chain([5, 7]) -> {:?}", matrix_chain(&[5, 7]));
    // Error paths: fewer than two numbers, or a dimension that is not positive.
    for dims in [vec![5], vec![10, 0, 5]] {
        match matrix_chain(&dims) {
            Ok(best) => println!("matrix_chain({dims:?}) -> {best:?}"),
            Err(e) => println!("matrix_chain({dims:?}) -> error: {e}"),
        }
    }
}
