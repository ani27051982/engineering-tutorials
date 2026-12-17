//! # Range queries demo
//!
//! A runnable tour of the two range-query trees in this lesson:
//! [`FenwickTree`] (prefix sums with point `add`/`update`) and
//! [`SegmentTree`] (range sum and range minimum with point `update`). Each
//! shows queries before and after an update, a one-element range, and an
//! invalid range, which returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example rangequery
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::datastructures::rangequery::fenwicktree::FenwickTree;
use dsa::datastructures::rangequery::segmenttree::SegmentTree;

/// Exercises the Fenwick tree, then the segment tree.
fn main() {
    println!("== Fenwick tree (binary indexed tree) ==");
    let mut fenwick = FenwickTree::new(&[3, 1, 4, 1, 5]);
    println!("new [3, 1, 4, 1, 5] -> to_vec {:?}", fenwick.to_vec());
    // Indexes are 0-based and ranges are inclusive at both ends.
    println!("prefix_sum(2) -> {:?} (3 + 1 + 4)", fenwick.prefix_sum(2));
    println!("range_sum(1, 3) -> {:?}", fenwick.range_sum(1, 3));
    fenwick.add(1, 10).expect("index 1 exists");
    println!("add(1, 10) -> {:?} (a[1] += 10)", fenwick.to_vec());
    fenwick.update(4, 0).expect("index 4 exists");
    println!("update(4, 0) -> {:?} (a[4] = 0)", fenwick.to_vec());
    println!("range_sum(0, 4) -> {:?}", fenwick.range_sum(0, 4));
    println!(
        "range_sum(2, 2) -> {:?} (one element)",
        fenwick.range_sum(2, 2)
    );
    match fenwick.range_sum(3, 1) {
        Ok(sum) => println!("range_sum(3, 1) -> {sum}"),
        Err(e) => println!("range_sum(3, 1) -> error: {e}"),
    }
    match fenwick.add(7, 1) {
        Ok(()) => println!("add(7, 1) -> ok"),
        Err(e) => println!("add(7, 1) -> error: {e}"),
    }

    println!();
    println!("== Segment tree ==");
    let mut segment = SegmentTree::new(&[5, 2, 8, 1, 9]);
    println!("new [5, 2, 8, 1, 9] -> to_vec {:?}", segment.to_vec());
    println!("range_sum(1, 3) -> {:?}", segment.range_sum(1, 3));
    println!("range_min(0, 2) -> {:?}", segment.range_min(0, 2));
    // update replaces the value (not +=) and fixes O(log n) parents.
    segment.update(3, 10).expect("index 3 exists");
    println!("update(3, 10) -> {:?}", segment.to_vec());
    println!(
        "range_sum(1, 3) -> {:?}, range_min(2, 4) -> {:?}",
        segment.range_sum(1, 3),
        segment.range_min(2, 4)
    );
    match segment.range_min(0, 5) {
        Ok(min) => println!("range_min(0, 5) -> {min}"),
        Err(e) => println!("range_min(0, 5) -> error: {e}"),
    }
}
