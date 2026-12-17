//! # Hash tables demo
//!
//! A runnable tour of the two collision strategies in this lesson:
//! [`ChainingHashTable`] (each bucket holds a list) and
//! [`LinearProbingHashTable`] (open addressing with tombstones). Both show
//! colliding keys, updates, removal, growth past the load factor and a
//! lookup of a missing key.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example hashtable
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::hashtable::chaining::ChainingHashTable;
use dsa::datastructures::hashtable::linearprobing::LinearProbingHashTable;
use dsa::datastructures::hashtable::{bucket, INITIAL_CAPACITY};

/// Runs the same script on both tables and prints one line per step.
fn main() {
    println!("== Bucket function ==");
    // 1, 9 and 17 all land in bucket 1 of an 8-slot table: guaranteed collisions.
    for key in [1, 9, 17, -7] {
        println!(
            "bucket({key}, {INITIAL_CAPACITY}) -> {}",
            bucket(key, INITIAL_CAPACITY)
        );
    }

    println!();
    println!("== Separate chaining ==");
    let mut chained = ChainingHashTable::new();
    for (key, name) in [(1, "one"), (9, "nine"), (17, "seventeen")] {
        chained.put(key, name);
    }
    println!(
        "put 1, 9, 17 (one bucket) -> len {}, items {:?}",
        chained.len(),
        chained.items()
    );
    println!(
        "put(1, \"uno\") -> {} (an update, not a new key)",
        chained.put(1, "uno")
    );
    println!("get(1) -> {:?}", chained.get(1));
    println!(
        "remove(9) -> {}, keys {:?}",
        chained.remove(9),
        chained.keys()
    );
    println!("get(42) -> {:?} (missing keys are None)", chained.get(42));
    // Past the load factor the table doubles and rehashes every key.
    for key in 100..110 {
        chained.put(key, "filler");
    }
    println!(
        "put 10 more keys -> len {}, capacity {}",
        chained.len(),
        chained.capacity()
    );

    println!();
    println!("== Linear probing ==");
    let mut probing = LinearProbingHashTable::new();
    for key in [1, 9, 17] {
        probing.put(key, key * 10); // slots 1, 2, 3
    }
    println!("put 1, 9, 17 -> items {:?}", probing.items());
    // Removing 9 leaves a tombstone in slot 2, so the probe for 17 keeps going.
    println!("remove(9) -> {}", probing.remove(9));
    println!(
        "get(17) -> {:?} (still found past the tombstone)",
        probing.get(17)
    );
    println!("contains(9) -> {}", probing.contains(9));
    println!(
        "remove(9) again -> {} (nothing to remove)",
        probing.remove(9)
    );
    for key in 100..110 {
        probing.put(key, 0);
    }
    println!(
        "put 10 more keys -> len {}, capacity {}",
        probing.len(),
        probing.capacity()
    );
}
