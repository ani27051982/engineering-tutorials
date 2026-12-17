//! # Remove duplicates demo
//!
//! A runnable tour of `remove_duplicates`: on sorted input a slow pointer
//! marks the end of the unique prefix and a fast pointer scans ahead;
//! numbers with runs of repeats, strings, a list with no repeats, all equal
//! values, and the empty list.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example twopointers_removeduplicates
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::twopointers::removeduplicates::remove_duplicates;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Remove duplicates (sorted input) ==");
    // Sorted means repeats are adjacent, so comparing with the last kept value is enough.
    println!(
        "remove_duplicates([0, 0, 1, 1, 1, 2, 3, 3]) -> {:?}",
        remove_duplicates(&[0, 0, 1, 1, 1, 2, 3, 3])
    );
    println!(
        "remove_duplicates([\"a\", \"a\", \"b\"]) -> {:?}",
        remove_duplicates(&["a", "a", "b"])
    );
    println!(
        "remove_duplicates([1, 2, 3]) -> {:?} (nothing to remove)",
        remove_duplicates(&[1, 2, 3])
    );
    println!(
        "remove_duplicates([4, 4, 4]) -> {:?}",
        remove_duplicates(&[4, 4, 4])
    );
    // Edge case. There is no error path: every input is valid.
    let empty: [i32; 0] = [];
    println!("remove_duplicates([]) -> {:?}", remove_duplicates(&empty));
}
