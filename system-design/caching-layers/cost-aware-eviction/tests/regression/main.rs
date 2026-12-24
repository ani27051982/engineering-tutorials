//! Regression suite, in three parts:
//!
//! 1. **Golden files** ([`golden_files`]): the scripts in
//!    `internal/scenarios.rs` run again and are compared with
//!    `tests/regression/golden/*.json`; and the claims that the README and
//!    the images make from them.
//! 2. **README tables** ([`readme`]): every number in them is checked
//!    against the golden files.
//! 3. **Named bugs** ([`named_bugs`]): one test per bug that is easy to
//!    reintroduce; the name says which.
//!
//! Run with `make test-regression` or `cargo test --test regression`.
//!
//! Author: Animesh Kumar Dubey

#[path = "../../internal/scenarios.rs"]
mod scenarios;

mod golden_files;
mod named_bugs;
mod readme;
