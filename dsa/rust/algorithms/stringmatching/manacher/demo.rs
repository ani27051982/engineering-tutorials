//! # Manacher's algorithm demo
//!
//! A runnable tour of `manacher`: the longest palindromic substring in
//! linear time, reusing the mirror image of radii already found inside a
//! known palindrome; odd and even length palindromes, a whole-string
//! palindrome, ties (the first one wins), and the empty string.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example stringmatching_manacher
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::stringmatching::manacher::manacher;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Manacher (longest palindromic substring) ==");
    // Inside a palindrome centred at c, position i mirrors 2c - i, so its radius
    // starts from the mirror's radius instead of from zero.
    for s in ["babad", "cbbd", "forgeeksskeegfor", "racecar", "abc"] {
        println!("manacher({s:?}) -> {:?}", manacher(s));
    }
    // Edge case. There is no error path: every string is valid.
    println!("manacher(\"\") -> {:?}", manacher(""));
}
