//! # Jump search demo
//!
//! A runnable tour of `jump_search`: jump ahead in blocks of about sqrt(n),
//! then scan back inside one block, on a sorted list with a repeated value,
//! the first and last elements, a missing value and an empty slice.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example searching_jumpsearch
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::searching::jumpsearch::jump_search;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Jump search ==");
    let items = [0, 1, 2, 3, 3, 3, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12];
    // 16 items: blocks of 4, so at most 4 jumps plus 4 steps back.
    println!("items -> {items:?}");
    println!("jump_search(items, 7) -> {:?}", jump_search(&items, &7));
    println!(
        "jump_search(items, 3) -> {:?} (the first of the 3s)",
        jump_search(&items, &3)
    );
    println!(
        "jump_search(items, 0) -> {:?}, jump_search(items, 12) -> {:?}",
        jump_search(&items, &0),
        jump_search(&items, &12)
    );
    // Missing values are None. There is no error path: every input is valid.
    println!("jump_search(items, 13) -> {:?}", jump_search(&items, &13));
    let empty: [i32; 0] = [];
    println!("jump_search([], 1) -> {:?}", jump_search(&empty, &1));
}
