//! # Dynamic array demo
//!
//! A runnable tour of [`DynamicArray`]: pushes that double the capacity
//! (4 -> 8), `insert`/`remove` shifting elements, `set`, `index_of`, and an
//! out-of-range `get` that returns an error instead of panicking.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example array
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::array::DynamicArray;

/// Builds a small array, shows every operation and prints one line per step.
fn main() {
    println!("== Dynamic array ==");
    let mut a = DynamicArray::new();
    println!(
        "new -> {:?} (len {}, capacity {})",
        a.to_vec(),
        a.len(),
        a.capacity()
    );

    // The fifth push finds the 4-slot buffer full and doubles it to 8.
    for x in [10, 20, 30, 40, 50] {
        a.push(x);
    }
    println!(
        "push 10, 20, 30, 40, 50 -> {:?} (len {}, capacity {})",
        a.to_vec(),
        a.len(),
        a.capacity()
    );

    println!("get(2) -> {:?}", a.get(2));
    // insert shifts everything from index 1 one place to the right: O(n).
    a.insert(1, 15).expect("index 1 is in 0..=len");
    println!("insert(1, 15) -> {:?}", a.to_vec());
    a.set(0, 5).expect("index 0 exists");
    println!("set(0, 5) -> {:?}", a.to_vec());
    let removed = a.remove(2).expect("index 2 exists");
    println!("remove(2) -> removed {removed}, now {:?}", a.to_vec());
    println!("index_of(40) -> {:?}", a.index_of(&40));
    println!(
        "index_of(99) -> {:?} (not found is None, never -1)",
        a.index_of(&99)
    );

    // Edge case: insert at index == len appends.
    let end = a.len();
    a.insert(end, 60)
        .expect("len itself is a valid insert position");
    println!("insert({end}, 60) appends -> {:?}", a.to_vec());

    // Error path: the index is checked and reported, the program keeps going.
    match a.get(99) {
        Ok(v) => println!("get(99) -> {v}"),
        Err(e) => println!("get(99) -> error: {e}"),
    }
    let empty: DynamicArray<i32> = DynamicArray::new();
    match empty.get(0) {
        Ok(v) => println!("empty.get(0) -> {v}"),
        Err(e) => println!("empty.get(0) -> error: {e}"),
    }
}
