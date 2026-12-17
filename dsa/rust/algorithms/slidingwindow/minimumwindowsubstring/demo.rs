//! # Minimum window substring demo
//!
//! A runnable tour of `minimum_window_substring`: expand the window until
//! it holds every character of the pattern (with repeats), then shrink it
//! from the left while it still does; the classic example, repeated pattern
//! letters, the whole string, no window, and an empty pattern.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example slidingwindow_minimumwindowsubstring
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::slidingwindow::minimumwindowsubstring::minimum_window_substring;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Minimum window substring ==");
    // A count of "still missing" characters tells when the window is complete.
    println!(
        "minimum_window_substring(\"ADOBECODEBANC\", \"ABC\") -> {:?}",
        minimum_window_substring("ADOBECODEBANC", "ABC")
    );
    println!(
        "minimum_window_substring(\"aaflslflsldkalskaaa\", \"aaa\") -> {:?}",
        minimum_window_substring("aaflslflsldkalskaaa", "aaa")
    );
    println!(
        "minimum_window_substring(\"abc\", \"cba\") -> {:?} (the whole string)",
        minimum_window_substring("abc", "cba")
    );
    // No window is the empty string. There is no error path: every input is valid.
    println!(
        "minimum_window_substring(\"a\", \"aa\") -> {:?} (needs two a's)",
        minimum_window_substring("a", "aa")
    );
    println!(
        "minimum_window_substring(\"abc\", \"\") -> {:?}",
        minimum_window_substring("abc", "")
    );
}
