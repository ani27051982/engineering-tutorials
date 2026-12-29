//! Regression suite.
//!
//! * [`golden_files`]: every worked example is run again and compared with
//!   its checked-in JSON in `golden/` (written by `make golden`), and the
//!   numbers the README and the diagrams quote are pinned.
//! * [`named_bugs`]: one test per bug that is easy to bring back; the test
//!   name says the bug.
//! * [`safety_bugs`]: the same for accidents that need two failures at once
//!   or an awkward moment, and a seeded random search over all of them.
//!
//! Run with `make test-regression` or `cargo test --test regression`.
//!
//! Author: Animesh Kumar Dubey

#[path = "../../internal/scenarios.rs"]
mod scenarios;

mod golden_files;
mod named_bugs;
mod safety_bugs;
