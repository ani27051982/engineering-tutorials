//! # Longest substring without repeats demo
//!
//! A runnable tour of `longest_substring_without_repeats`: grow the window
//! on the right and, when a character repeats, jump the left edge past its
//! previous position; classic examples, a case where the left edge must not
//! move backwards ("abba"), all-equal and all-distinct strings, and the
//! empty string.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example slidingwindow_longestsubstringwithoutrepeats
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::slidingwindow::longestsubstringwithoutrepeats::longest_substring_without_repeats;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Longest substring without repeats ==");
    for s in ["abcabcbb", "pwwkew", "dvdf"] {
        println!(
            "longest_substring_without_repeats({s:?}) -> {:?}",
            longest_substring_without_repeats(s)
        );
    }
    // At the second 'a', its last position (0) is left of the window start (2):
    // the start must stay at 2, not move back to 1.
    println!(
        "longest_substring_without_repeats(\"abba\") -> {:?}",
        longest_substring_without_repeats("abba")
    );
    println!(
        "longest_substring_without_repeats(\"bbbb\") -> {:?}",
        longest_substring_without_repeats("bbbb")
    );
    println!(
        "longest_substring_without_repeats(\"abcdef\") -> {:?}",
        longest_substring_without_repeats("abcdef")
    );
    // Edge case. There is no error path: every string is valid.
    println!(
        "longest_substring_without_repeats(\"\") -> {:?}",
        longest_substring_without_repeats("")
    );
}
