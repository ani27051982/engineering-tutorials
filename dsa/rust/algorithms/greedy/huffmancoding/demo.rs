//! # Huffman coding demo
//!
//! A runnable tour of the Huffman lesson: `huffman_codes` builds a
//! prefix-free code by repeatedly merging the two least frequent trees, and
//! `huffman_total_bits` gives the encoded length; a small and a textbook
//! frequency table, a single symbol, and invalid tables, which return
//! errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example greedy_huffmancoding
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::greedy::huffmancoding::{huffman_codes, huffman_total_bits};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Huffman coding ==");
    // The rarest symbols end up deepest in the tree, so they get the longest codes.
    println!(
        "huffman_codes([(a, 1), (b, 1), (c, 2)]) -> {:?}",
        huffman_codes(&[("a", 1), ("b", 1), ("c", 2)])
    );
    let clrs = [
        ("a", 45),
        ("b", 13),
        ("c", 12),
        ("d", 16),
        ("e", 9),
        ("f", 5),
    ];
    if let Ok(codes) = huffman_codes(&clrs) {
        for (symbol, code) in &codes {
            println!("  {symbol} -> {code}");
        }
    }
    // 224 bits, against 300 for a fixed 3-bit code over 100 characters.
    println!(
        "huffman_total_bits(textbook table) -> {:?}",
        huffman_total_bits(&clrs)
    );
    // Edge case: one symbol still needs a 1-bit code.
    println!(
        "huffman_codes([(x, 7)]) -> {:?}",
        huffman_codes(&[("x", 7)])
    );
    for bad in [vec![], vec![("a", 0)], vec![("a", 1), ("a", 2)]] {
        match huffman_codes(&bad) {
            Ok(codes) => println!("huffman_codes({bad:?}) -> {codes:?}"),
            Err(e) => println!("huffman_codes({bad:?}) -> error: {e}"),
        }
    }
}
