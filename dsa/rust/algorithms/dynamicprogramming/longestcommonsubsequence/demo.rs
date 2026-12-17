//! # Longest common subsequence demo
//!
//! A runnable tour of `lcs`: the length of the longest sequence of
//! characters that appears in both strings in order (not necessarily
//! adjacent), filled into a (len a + 1) by (len b + 1) table; classic
//! examples, identical strings, nothing in common and an empty string.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example dynamicprogramming_longestcommonsubsequence
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::dynamicprogramming::longestcommonsubsequence::lcs;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Longest common subsequence ==");
    // table[i][j] = LCS of the first i chars of a and the first j chars of b.
    println!(
        "lcs(\"AGGTAB\", \"GXTXAYB\") -> {} (\"GTAB\")",
        lcs("AGGTAB", "GXTXAYB")
    );
    println!(
        "lcs(\"ABCBDAB\", \"BDCABA\") -> {}",
        lcs("ABCBDAB", "BDCABA")
    );
    println!("lcs(\"same\", \"same\") -> {}", lcs("same", "same"));
    println!(
        "lcs(\"abc\", \"xyz\") -> {} (nothing in common)",
        lcs("abc", "xyz")
    );
    // Edge case. There is no error path: every pair of strings is valid.
    println!("lcs(\"\", \"abc\") -> {}", lcs("", "abc"));
}
