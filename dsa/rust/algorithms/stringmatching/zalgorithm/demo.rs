//! # Z-algorithm demo
//!
//! A runnable tour of the Z-algorithm lesson: `z_array` gives, for each
//! position, the length of the longest substring starting there that is
//! also a prefix of the string, and `z_search` runs it on pattern +
//! separator + text; matches, no match, and an empty pattern, which returns
//! an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example stringmatching_zalgorithm
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::stringmatching::zalgorithm::{z_array, z_search};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Z-algorithm ==");
    // z[i] = how far the string starting at i agrees with the start of the string.
    println!("z_array(\"aabxaab\") -> {:?}", z_array("aabxaab"));
    println!("z_array(\"aaaaa\") -> {:?}", z_array("aaaaa"));
    // A position whose z value reaches the pattern length is a match.
    println!(
        "z_search(\"banana\", \"ana\") -> {:?}",
        z_search("banana", "ana")
    );
    println!(
        "z_search(\"abracadabra\", \"abra\") -> {:?}",
        z_search("abracadabra", "abra")
    );
    println!(
        "z_search(\"hello\", \"xyz\") -> {:?}",
        z_search("hello", "xyz")
    );
    println!("z_array(\"\") -> {:?}", z_array(""));
    // Error path: an empty pattern would "match" everywhere, so it is rejected.
    match z_search("abc", "") {
        Ok(found) => println!("z_search(\"abc\", \"\") -> {found:?}"),
        Err(e) => println!("z_search(\"abc\", \"\") -> error: {e}"),
    }
}
