//! # Naive string matching demo
//!
//! A runnable tour of `naive_search`: try the pattern at every position of
//! the text and compare character by character; overlapping matches, a
//! match at the very end, no match, a pattern longer than the text, and an
//! empty pattern, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example stringmatching_naive
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::stringmatching::naive::naive_search;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Naive string matching ==");
    // O(n·m): each of the n - m + 1 starting positions may compare up to m characters.
    println!(
        "naive_search(\"abracadabra\", \"abra\") -> {:?}",
        naive_search("abracadabra", "abra")
    );
    println!(
        "naive_search(\"aaaa\", \"aa\") -> {:?} (overlapping)",
        naive_search("aaaa", "aa")
    );
    println!(
        "naive_search(\"hello\", \"lo\") -> {:?}",
        naive_search("hello", "lo")
    );
    println!(
        "naive_search(\"hello\", \"xyz\") -> {:?}",
        naive_search("hello", "xyz")
    );
    println!(
        "naive_search(\"hi\", \"high\") -> {:?} (pattern longer than text)",
        naive_search("hi", "high")
    );
    // Error path: an empty pattern would "match" everywhere, so it is rejected.
    match naive_search("abc", "") {
        Ok(found) => println!("naive_search(\"abc\", \"\") -> {found:?}"),
        Err(e) => println!("naive_search(\"abc\", \"\") -> error: {e}"),
    }
}
