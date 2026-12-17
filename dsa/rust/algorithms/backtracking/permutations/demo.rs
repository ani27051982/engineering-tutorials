//! # Permutations demo
//!
//! A runnable tour of `permutations`: build each ordering by choosing an
//! unused item for the next position and undoing the choice on the way
//! back; three numbers (3! = 6 orderings, in lexicographic order of
//! positions), letters, repeated values (kept as distinct positions), one
//! item and none.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example backtracking_permutations
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::backtracking::permutations::permutations;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Permutations ==");
    println!("permutations([1, 2, 3]) -> {:?}", permutations(&[1, 2, 3]));
    println!(
        "permutations([a, b, c]).len() -> {} (3! = 6)",
        permutations(&['a', 'b', 'c']).len()
    );
    // Equal values are different positions, so [1, 1] gives two identical orderings.
    println!("permutations([1, 1]) -> {:?}", permutations(&[1, 1]));
    // Edge cases. There is no error path: every input is valid.
    println!("permutations([7]) -> {:?}", permutations(&[7]));
    let none: [i32; 0] = [];
    println!(
        "permutations([]) -> {:?} (one empty ordering)",
        permutations(&none)
    );
}
