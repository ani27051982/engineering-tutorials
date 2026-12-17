//! # Bucket sort demo
//!
//! A runnable tour of `bucket_sort`: spread values over buckets by range,
//! sort each bucket, concatenate; on evenly spread values, duplicates,
//! negatives, all-equal input, and the empty and one-element edge cases.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example sorting_bucketsort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::sorting::bucketsort::bucket_sort;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Bucket sort ==");
    let input = [42, 7, 93, 18, 64, 7, 55, 30];
    // Values map to buckets by where they fall between min and max.
    println!("bucket_sort({input:?}) -> {:?}", bucket_sort(&input));
    println!(
        "bucket_sort([3, -8, 0, -8, 12]) -> {:?} (negatives)",
        bucket_sort(&[3, -8, 0, -8, 12])
    );
    // All equal: min == max, so everything lands in one bucket.
    println!("bucket_sort([5, 5, 5]) -> {:?}", bucket_sort(&[5, 5, 5]));
    // Edge cases. There is no error path: every input is valid.
    println!(
        "bucket_sort([]) -> {:?}, bucket_sort([42]) -> {:?}",
        bucket_sort(&[]),
        bucket_sort(&[42])
    );
}
