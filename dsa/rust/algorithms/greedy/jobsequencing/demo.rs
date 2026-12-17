//! # Job sequencing with deadlines demo
//!
//! A runnable tour of `job_sequencing`: unit-time jobs with deadlines and
//! profits, taken most profitable first, each into the latest free slot
//! before its deadline; a classic example, jobs that all compete for one
//! slot, an empty list, and invalid jobs, which return errors.
//!
//! Run it from `dsa/rust`:
//!
//! ```text
//! cargo run --example greedy_jobsequencing
//! ```
//!
//! Rust cannot put `fn main` inside a library module such as `mod.rs`, so
//! the demo is this `demo.rs` next to the lesson, registered in `Cargo.toml`
//! as an `[[example]]` that uses the crate like any other caller.
//!
//! Author: Animesh Kumar Dubey

use dsa::algorithms::greedy::jobsequencing::job_sequencing;

/// Runs the lesson on small inputs and prints one line per step.
fn main() {
    println!("== Job sequencing ==");
    let jobs = [
        ("a", 2, 100),
        ("b", 1, 19),
        ("c", 2, 27),
        ("d", 1, 25),
        ("e", 3, 15),
    ];
    println!("jobs (id, deadline, profit) -> {jobs:?}");
    // a takes slot 2 (its latest), c then takes slot 1, d and b find no slot left, e takes slot 3.
    match job_sequencing(&jobs) {
        Ok(plan) => println!(
            "job_sequencing -> profit {}, {} jobs, schedule {:?}",
            plan.profit, plan.count, plan.schedule
        ),
        Err(e) => println!("job_sequencing -> error: {e}"),
    }
    println!(
        "job_sequencing([(x, 1, 5), (y, 1, 9)]) -> {:?}",
        job_sequencing(&[("x", 1, 5), ("y", 1, 9)])
    );
    println!("job_sequencing([]) -> {:?}", job_sequencing(&[]));
    match job_sequencing(&[("late", 0, 10)]) {
        Ok(plan) => println!("job_sequencing([(late, 0, 10)]) -> {plan:?}"),
        Err(e) => println!("job_sequencing([(late, 0, 10)]) -> error: {e}"),
    }
    match job_sequencing(&[("loss", 1, -5)]) {
        Ok(plan) => println!("job_sequencing([(loss, 1, -5)]) -> {plan:?}"),
        Err(e) => println!("job_sequencing([(loss, 1, -5)]) -> error: {e}"),
    }
}
