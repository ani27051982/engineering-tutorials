//! Regression tests.
//!
//! * `fixture_cases.rs` replays every case in the shared
//!   `designpatterns/fixtures/regression/*.json` files. All six languages
//!   must agree with the reference in `tools/generate_fixtures.py`.
//! * `named_bugs.rs` holds one test per easy-to-reintroduce bug; each test
//!   name says which bug it guards against.
//! * Each newer group has a fixture file and a named-bug file of its own:
//!   `gof1_*`, `gof2_*` and `gof3_*` for the Gang of Four additions,
//!   `resilience_*` (bulkhead, rate limiter, timeout, fallback, health check),
//!   `microservices_data_*` (database per service, CQRS, event sourcing,
//!   idempotent consumer, dead letter queue), `communication_*` (service
//!   discovery, API composition, backend for frontend, pub/sub),
//!   `deployment_*` (sidecar, strangler fig, blue/green, canary, feature
//!   flags) and `observability_*` (distributed tracing, log aggregation,
//!   correlation id).
//!
//! Run with `make test-regression` (`cargo test --test regression`).
//!
//! Author: Animesh Kumar Dubey

mod communication_bugs;
mod communication_fixtures;
mod deployment_bugs;
mod deployment_fixtures;
mod fixture_cases;
mod fixtures;
mod gof1_bugs;
mod gof1_fixtures;
mod gof2_fixtures;
mod gof2_named_bugs;
mod gof3_fixture_cases;
mod gof3_named_bugs;
mod microservices_data_bugs;
mod microservices_data_fixtures;
mod named_bugs;
mod observability_bugs;
mod observability_fixtures;
mod resilience_bugs;
mod resilience_fixtures;
