//! # Trie demo
//!
//! A runnable tour of [`Trie`]: inserting words that share prefixes,
//! `search` versus `starts_with`, counting and autocompleting by prefix,
//! deleting a word (and pruning nodes nobody else needs), and the edge cases
//! of the empty prefix and a missing word.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example trie
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::trie::Trie;

/// Builds a small dictionary and prints one line per operation.
fn main() {
    println!("== Trie ==");
    let mut trie = Trie::new();
    for word in ["car", "card", "care", "cat", "dog"] {
        trie.insert(word);
    }
    // "car", "card" and "care" share the nodes c -> a -> r.
    println!(
        "insert car, card, care, cat, dog -> len {}, node_count {}",
        trie.len(),
        trie.node_count()
    );
    println!(
        "insert(\"car\") again -> {} (already stored)",
        trie.insert("car")
    );
    // A prefix is only a word if its last node is marked as an end of word.
    println!(
        "search(\"car\") -> {}, search(\"ca\") -> {}",
        trie.search("car"),
        trie.search("ca")
    );
    println!(
        "starts_with(\"ca\") -> {}, starts_with(\"cow\") -> {}",
        trie.starts_with("ca"),
        trie.starts_with("cow")
    );
    println!("count_prefix(\"car\") -> {}", trie.count_prefix("car"));
    println!("autocomplete(\"car\") -> {:?}", trie.autocomplete("car"));
    println!(
        "autocomplete(\"\") -> {:?} (every word, sorted)",
        trie.autocomplete("")
    );
    println!(
        "delete(\"card\") -> {}, autocomplete(\"car\") {:?}",
        trie.delete("card"),
        trie.autocomplete("car")
    );
    println!(
        "node_count after delete -> {} (the 'd' node was pruned)",
        trie.node_count()
    );
    // Not an error in this API: deleting a missing word just returns false.
    println!("delete(\"cow\") -> {} (not stored)", trie.delete("cow"));
    println!("autocomplete(\"x\") -> {:?}", trie.autocomplete("x"));
}
