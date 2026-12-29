//! Integration suite: the pieces of the store working together.
//!
//! * [`cluster_scenarios`]: long failure stories on the simulated cluster
//!   (crashes during writes, hinted handoff, read repair and anti-entropy
//!   together), ending with every replica of every key in agreement.
//! * [`http_front_end`]: the same operations through the HTTP front end on
//!   127.0.0.1 (port 0, so the OS picks a free port), with concurrent
//!   clients.
//! * [`storage_and_membership`]: WAL crash recovery (group commit, torn
//!   records), deletes across an outage and the tombstone grace period,
//!   nodes joining and leaving under failures, and routing by the failure
//!   detector's verdict.
//! * [`observability_http`]: `/metrics`, request ids in the JSON logs,
//!   per-request consistency levels, crash and membership endpoints, and a
//!   short real-HTTP load test (correctness only).
//!
//! Apart from the raw-socket tests of the HTTP limits, which wait for a
//! deadline of the server to pass, nothing here sleeps or depends on timing: failures happen exactly where
//! a test injects them, and "random" choices come from a seeded generator.
//!
//! Run with `make test-integration` or `cargo test --test integration`.
//!
//! Author: Animesh Kumar Dubey

mod cluster_scenarios;
mod http_front_end;
mod http_limits;
mod observability_http;
mod random_failures;
mod storage_and_membership;
mod support;
