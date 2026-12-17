//! # Knuth-Morris-Pratt demo
//!
//! A runnable tour of the KMP lesson: `prefix_function` records, for each
//! prefix of the pattern, the longest proper prefix that is also a suffix,
//! and `kmp_search` uses it to never move backwards in the text;
//! overlapping matches, no match, and an empty pattern, which returns an
//! error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example stringmatching_kmp
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::stringmatching::kmp::{kmp_search, prefix_function};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Knuth-Morris-Pratt ==");
    // pi[i] = length of the longest proper prefix of pattern[..=i] that is also its suffix.
    println!(
        "prefix_function(\"ababaca\") -> {:?}",
        prefix_function("ababaca")
    );
    println!("prefix_function(\"aaaa\") -> {:?}", prefix_function("aaaa"));
    // After a match, the search continues from pi[m - 1], which finds overlaps.
    println!(
        "kmp_search(\"abababa\", \"aba\") -> {:?}",
        kmp_search("abababa", "aba")
    );
    println!(
        "kmp_search(\"abracadabra\", \"abra\") -> {:?}",
        kmp_search("abracadabra", "abra")
    );
    println!(
        "kmp_search(\"hello\", \"xyz\") -> {:?}",
        kmp_search("hello", "xyz")
    );
    println!("prefix_function(\"\") -> {:?}", prefix_function(""));
    // Error path: an empty pattern would "match" everywhere, so it is rejected.
    match kmp_search("abc", "") {
        Ok(found) => println!("kmp_search(\"abc\", \"\") -> {found:?}"),
        Err(e) => println!("kmp_search(\"abc\", \"\") -> error: {e}"),
    }
}
