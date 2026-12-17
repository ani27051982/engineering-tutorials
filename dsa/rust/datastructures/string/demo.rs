//! # Strings demo
//!
//! A runnable tour of the string lesson: the free functions
//! [`reverse_words`], [`is_anagram`], [`rle_encode`]/[`rle_decode`] and
//! [`longest_common_prefix`], and the growable [`StringBuilder`] (append,
//! insert, delete, reverse, capacity doubling). Run-length encoding a string
//! that already contains digits shows the error path.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example string
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::string::builder::StringBuilder;
use dsa::datastructures::string::{
    is_anagram, longest_common_prefix, reverse_words, rle_decode, rle_encode,
};

/// Calls each string function, then drives a `StringBuilder`.
fn main() {
    println!("== String functions ==");
    // Extra spaces anywhere collapse to single spaces in the output.
    println!(
        "reverse_words(\"  the sky   is blue \") -> {:?}",
        reverse_words("  the sky   is blue ")
    );
    println!("reverse_words(\"   \") -> {:?}", reverse_words("   "));
    println!(
        "is_anagram(\"listen\", \"silent\") -> {}",
        is_anagram("listen", "silent")
    );
    println!(
        "is_anagram(\"aab\", \"abb\") -> {} (same letters, other counts)",
        is_anagram("aab", "abb")
    );
    let encoded = rle_encode("aaabcc").expect("no digits in the input");
    println!("rle_encode(\"aaabcc\") -> {encoded:?}");
    println!("rle_decode({encoded:?}) -> {:?}", rle_decode(&encoded));
    println!(
        "longest_common_prefix([flower, flow, flight]) -> {:?}",
        longest_common_prefix(&["flower", "flow", "flight"])
    );
    println!(
        "longest_common_prefix([dog, racecar]) -> {:?}",
        longest_common_prefix(&["dog", "racecar"])
    );
    // A digit in the input would be ambiguous once encoded ("a1" -> "1a11").
    match rle_encode("a1") {
        Ok(s) => println!("rle_encode(\"a1\") -> {s:?}"),
        Err(e) => println!("rle_encode(\"a1\") -> error: {e}"),
    }
    match rle_decode("3") {
        Ok(s) => println!("rle_decode(\"3\") -> {s:?}"),
        Err(e) => println!("rle_decode(\"3\") -> error: {e}"),
    }

    println!();
    println!("== StringBuilder ==");
    let mut sb = StringBuilder::new();
    sb.append("world");
    println!(
        "append(\"world\") -> {:?} (capacity {})",
        sb.to_string(),
        sb.capacity()
    );
    sb.insert(0, "hello ").expect("0 is a valid position");
    println!("insert(0, \"hello \") -> {:?}", sb.to_string());
    // 19 characters no longer fit in 16, so the buffer doubles to 32.
    sb.append(", again!");
    println!(
        "append(\", again!\") -> {:?} (len {}, capacity {})",
        sb.to_string(),
        sb.len(),
        sb.capacity()
    );
    sb.delete(5, 11).expect("5..11 is in range");
    println!("delete(5, 11) -> {:?}", sb.to_string());
    println!("char_at(1) -> {:?}", sb.char_at(1));
    sb.reverse();
    println!("reverse -> {:?}", sb.to_string());
    match sb.char_at(99) {
        Ok(c) => println!("char_at(99) -> {c:?}"),
        Err(e) => println!("char_at(99) -> error: {e}"),
    }
    sb.clear();
    println!("clear -> {:?} (is_empty {})", sb.to_string(), sb.is_empty());
}
