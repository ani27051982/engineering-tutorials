//! # Timsort demo
//!
//! A runnable tour of `tim_sort`: natural runs found and merged, input with
//! long ascending and descending runs, a custom comparator, the stable
//! `tim_sort_by_key`, and the empty and one-element edge cases.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example sorting_timsort
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::sorting::timsort::{tim_sort, tim_sort_by, tim_sort_by_key, MIN_RUN};

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Timsort ==");
    let input = [5, 2, 9, 1, 5, 6];
    // The input slice is borrowed, never changed: the sort returns a new Vec.
    println!("tim_sort({input:?}) -> {:?}", tim_sort(&input));
    // Already ordered stretches are found as runs, so nearly sorted input is cheap.
    println!(
        "tim_sort([5, 4, 3, 2, 1]) -> {:?} (reversed input)",
        tim_sort(&[5, 4, 3, 2, 1])
    );
    println!(
        "tim_sort([1, 2, 3, 4, 5]) -> {:?} (already sorted)",
        tim_sort(&[1, 2, 3, 4, 5])
    );
    println!(
        "tim_sort_by(descending) -> {:?}",
        tim_sort_by(&input, |a, b| b.cmp(a))
    );
    // Stable: records with equal keys keep their input order ("b" before "a").
    let records = [(2, "b"), (1, "z"), (2, "a")];
    println!(
        "tim_sort_by_key({records:?}, key .0) -> {:?}",
        tim_sort_by_key(&records, |r| r.0)
    );
    // Edge cases: nothing to sort. There is no error path: every input is valid.
    let empty: [i32; 0] = [];
    println!(
        "tim_sort([]) -> {:?}, tim_sort([42]) -> {:?}",
        tim_sort(&empty),
        tim_sort(&[42])
    );
    // 50 rising then 50 falling values: two natural runs (the falling one is
    // reversed in place), merged once. MIN_RUN is the shortest run it builds.
    let runs: Vec<i32> = (0..50).chain((0..50).rev()).collect();
    let sorted = tim_sort(&runs);
    println!(
        "tim_sort(0..50 then 49..=0) -> first {:?}, last {:?}, MIN_RUN {MIN_RUN}",
        &sorted[..4],
        &sorted[96..]
    );
}
