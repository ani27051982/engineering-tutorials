//! # Disjoint set (union-find) demo
//!
//! A runnable tour of [`DisjointSet`]: unions that merge groups, a union of
//! two already-connected elements, `connected`, `size_of`, the group count
//! and listing, and an out-of-range element, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example disjointset
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::disjointset::DisjointSet;

/// Merges a few elements of `0..6` and prints one line per step.
fn main() {
    println!("== Disjoint set (union-find) ==");
    let mut sets = DisjointSet::new(6);
    println!(
        "new(6) -> count {}, groups {:?}",
        sets.count(),
        sets.groups()
    );
    println!("union(0, 1) -> {:?}", sets.union(0, 1));
    println!("union(2, 3) -> {:?}", sets.union(2, 3));
    println!(
        "union(1, 3) -> {:?} (joins the two pairs)",
        sets.union(1, 3)
    );
    // Already in the same group: nothing changes and union says so.
    println!("union(0, 2) -> {:?} (already connected)", sets.union(0, 2));
    println!(
        "connected(0, 3) -> {:?}, connected(0, 4) -> {:?}",
        sets.connected(0, 3),
        sets.connected(0, 4)
    );
    println!(
        "size_of(2) -> {:?}, size_of(5) -> {:?}",
        sets.size_of(2),
        sets.size_of(5)
    );
    // find compresses the path, so later finds on this element are O(1).
    println!("find(3) == find(0) -> {}", sets.find(3) == sets.find(0));
    println!("count -> {}, groups -> {:?}", sets.count(), sets.groups());

    // Edge case: an empty structure has no groups at all.
    let mut empty = DisjointSet::new(0);
    println!(
        "new(0) -> is_empty {}, groups {:?}",
        empty.is_empty(),
        empty.groups()
    );

    // Error path: element 9 does not exist in 0..6.
    match sets.union(0, 9) {
        Ok(merged) => println!("union(0, 9) -> {merged}"),
        Err(e) => println!("union(0, 9) -> error: {e}"),
    }
}
