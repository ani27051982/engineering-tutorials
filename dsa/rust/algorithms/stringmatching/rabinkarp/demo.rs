//! # Rabin-Karp demo
//!
//! A runnable tour of the Rabin-Karp lesson: `rabin_karp_hash` is a
//! polynomial hash modulo a prime, and `rabin_karp_search` rolls it along
//! the text in O(1) per step, comparing characters only when the hashes
//! agree; matches, no match, and an empty pattern, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example stringmatching_rabinkarp
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::stringmatching::rabinkarp::{
    rabin_karp_hash, rabin_karp_search, BASE, MODULUS,
};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Rabin-Karp ==");
    println!("BASE {BASE}, MODULUS {MODULUS}");
    // hash("ab") = 'a' * 256 + 'b' = 97 * 256 + 98.
    println!("rabin_karp_hash(\"ab\") -> {}", rabin_karp_hash("ab"));
    println!("rabin_karp_hash(\"abra\") -> {}", rabin_karp_hash("abra"));
    // Rolling: drop the leading character's term, shift, add the new character.
    println!(
        "rabin_karp_search(\"abracadabra\", \"abra\") -> {:?}",
        rabin_karp_search("abracadabra", "abra")
    );
    println!(
        "rabin_karp_search(\"aaaa\", \"aa\") -> {:?}",
        rabin_karp_search("aaaa", "aa")
    );
    println!(
        "rabin_karp_search(\"hello\", \"xyz\") -> {:?}",
        rabin_karp_search("hello", "xyz")
    );
    // Error path: an empty pattern would "match" everywhere, so it is rejected.
    match rabin_karp_search("abc", "") {
        Ok(found) => println!("rabin_karp_search(\"abc\", \"\") -> {found:?}"),
        Err(e) => println!("rabin_karp_search(\"abc\", \"\") -> error: {e}"),
    }
}
