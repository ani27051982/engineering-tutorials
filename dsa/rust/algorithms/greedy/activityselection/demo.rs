//! # Activity selection demo
//!
//! A runnable tour of `activity_selection`: pick the most non-overlapping
//! activities by always taking the one that finishes first; a classic
//! example (indexes refer to the input order), activities that touch end to
//! start, an empty list, and an activity that ends before it starts, which
//! returns an error.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example greedy_activityselection
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::greedy::activityselection::activity_selection;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Activity selection ==");
    let activities = [(1, 4), (3, 5), (0, 6), (5, 7), (8, 9)];
    println!("activities (start, finish) -> {activities:?}");
    // Finishing first leaves the most room for the rest.
    println!(
        "activity_selection -> {:?} (indexes)",
        activity_selection(&activities)
    );
    // An activity may start exactly when the previous one finishes.
    println!(
        "activity_selection([(1, 2), (2, 3), (3, 4)]) -> {:?}",
        activity_selection(&[(1, 2), (2, 3), (3, 4)])
    );
    println!("activity_selection([]) -> {:?}", activity_selection(&[]));
    match activity_selection(&[(1, 3), (5, 2)]) {
        Ok(picked) => println!("activity_selection([(1, 3), (5, 2)]) -> {picked:?}"),
        Err(e) => println!("activity_selection([(1, 3), (5, 2)]) -> error: {e}"),
    }
}
