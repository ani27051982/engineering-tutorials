//! Regression suite, in two parts:
//!
//! 1. **Golden files** ([`golden_files`]): the deterministic scripts in
//!    `internal/scenarios.rs` are run again and compared with
//!    `tests/regression/golden/*.json`, which `make golden` writes from the
//!    same scripts. A difference means behaviour changed; if the change is
//!    intended, regenerate and review the diff.
//! 2. **Named bug regressions** ([`named_bugs`]): one test per bug that is
//!    easy to reintroduce; the test name says which bug. The storage
//!    engine, consistency-level, failure-detector and rebalancing bugs are
//!    in [`named_bugs_deeper`].
//!
//! Run with `make test-regression` or `cargo test --test regression`.
//!
//! Author: Animesh Kumar Dubey

#[path = "../../internal/scenarios.rs"]
mod scenarios;

mod golden_files;
mod named_bugs;
mod named_bugs_deeper;
