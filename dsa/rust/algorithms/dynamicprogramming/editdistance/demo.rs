//! # Edit distance demo
//!
//! A runnable tour of `edit_distance` (Levenshtein): the fewest
//! single-character inserts, deletes and substitutions that turn one string
//! into another; classic examples, identical strings, and the empty-string
//! edge cases whose first row and column are the classic initialisation
//! bug.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example dynamicprogramming_editdistance
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::dynamicprogramming::editdistance::edit_distance;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Edit distance ==");
    // kitten -> sitten (substitute) -> sittin (substitute) -> sitting (insert).
    println!(
        "edit_distance(\"kitten\", \"sitting\") -> {}",
        edit_distance("kitten", "sitting")
    );
    println!(
        "edit_distance(\"horse\", \"ros\") -> {}",
        edit_distance("horse", "ros")
    );
    println!(
        "edit_distance(\"flaw\", \"lawn\") -> {}",
        edit_distance("flaw", "lawn")
    );
    println!(
        "edit_distance(\"same\", \"same\") -> {}",
        edit_distance("same", "same")
    );
    // Edge cases: from "" every character must be inserted, to "" deleted.
    // There is no error path: every pair of strings is valid.
    println!(
        "edit_distance(\"\", \"abc\") -> {}",
        edit_distance("", "abc")
    );
    println!(
        "edit_distance(\"abc\", \"\") -> {}",
        edit_distance("abc", "")
    );
}
