//! Regression suite, in two parts:
//!
//! 1. **Shared fixtures**: every case in `../fixtures/regression/*.json`
//!    (relative to this language folder). The same files are read by all six
//!    languages and were produced by the reference implementations in
//!    `tools/generate_fixtures.py`, so a mismatch here means this crate
//!    disagrees with the reference.
//! 2. **Named bug regressions** (`named_bugs.rs`): one test per bug that is
//!    easy to reintroduce; the test name says which bug.
//!
//! Run with `make test-regression` or `cargo test --test regression`.

mod fixtures;

mod algorithms_fixtures;
mod datastructures_fixtures;
mod named_bugs;
