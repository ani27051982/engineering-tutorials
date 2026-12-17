//! Regression tests.
//!
//! * `fixture_cases.rs` replays every case in the shared
//!   `designpatterns/fixtures/regression/*.json` files. All six languages
//!   must agree with the reference in `tools/generate_fixtures.py`.
//! * `named_bugs.rs` holds one test per easy-to-reintroduce bug; each test
//!   name says which bug it guards against.
//!
//! Run with `make test-regression` (`cargo test --test regression`).

mod fixture_cases;
mod fixtures;
mod gof1_bugs;
mod gof1_fixtures;
mod gof2_fixtures;
mod gof2_named_bugs;
mod gof3_fixture_cases;
mod gof3_named_bugs;
mod named_bugs;
