//! Regression suite, in two parts:
//!
//! 1. **Shared fixtures**: every case in `../fixtures/regression/**/*.json`
//!    (relative to this language folder). The same files are read by all six
//!    languages and were produced by the reference implementations in
//!    `tools/generate_fixtures.py`, so a mismatch here means this crate
//!    disagrees with the reference. One test file per fixture file, named
//!    `<area>_<name>_fixture.rs` (for example `algorithms_sorting_fixture.rs`
//!    for `algorithms/sorting.json`).
//! 2. **Named bug regressions** (`*_named_bugs.rs`): one test per bug that is
//!    easy to reintroduce; the test name says which bug.
//!
//! **Adding a test**: create a new `.rs` file in this folder. Do not edit
//! this file or `support.rs`: `build.rs` declares every `.rs` file here as a
//! module (except `main.rs` and `support.rs`) and the `include!` below pulls
//! those declarations in. Fixture loading and op-script replay live in
//! `support.rs` (`use crate::support::{load, run_scripts, ...};`).
//!
//! Run with `make test-regression` or `cargo test --test regression`.
//!
//! Author: Animesh Kumar Dubey

mod support;

include!(concat!(env!("OUT_DIR"), "/regression_modules.rs"));
