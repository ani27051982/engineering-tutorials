//! # Valid palindrome demo
//!
//! A runnable tour of `is_palindrome`: two pointers walk in from both ends,
//! skipping anything that is not a letter or digit and ignoring case; a
//! famous sentence, a near miss, digits, and the empty and punctuation-only
//! strings.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example twopointers_validpalindrome
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::twopointers::validpalindrome::is_palindrome;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Valid palindrome ==");
    for text in [
        "A man, a plan, a canal: Panama",
        "race a car",
        "No 'x' in Nixon",
        "12321",
        "123ab",
    ] {
        println!("is_palindrome({text:?}) -> {}", is_palindrome(text));
    }
    // Edge cases: nothing left to compare reads the same both ways.
    // There is no error path: every string is valid.
    println!(
        "is_palindrome(\"\") -> {}, is_palindrome(\".,!\") -> {}",
        is_palindrome(""),
        is_palindrome(".,!")
    );
}
