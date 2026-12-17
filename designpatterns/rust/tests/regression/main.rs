//! Regression tests.
//!
//! * `fixture_cases.rs` replays every case in the shared
//!   `designpatterns/fixtures/regression/*.json` files. All six languages
//!   must agree with the reference in `tools/generate_fixtures.py`.
//! * `resilience_fixtures.rs` replays the resilience lessons' fixtures
//!   (bulkhead, ratelimiter, timeout, fallback, healthcheck) and
//!   `resilience_bugs.rs` holds their named bug regressions.
//! * `named_bugs.rs` holds one test per easy-to-reintroduce bug; each test
//!   name says which bug it guards against.
//! * `microservices_data_fixtures.rs` and `microservices_data_bugs.rs` do the
//!   same for the microservices data patterns (database per service, CQRS,
//!   event sourcing, idempotent consumer, dead letter queue).
//! * `communication_fixtures.rs` and `communication_bugs.rs` do the same for
//!   service discovery, API composition, backend for frontend and pub/sub.
//! * `observability_fixtures.rs` replays the distributed tracing, log
//!   aggregation and correlation id fixtures; `observability_bugs.rs` holds
//!   their named bug tests.
//!
//! Run with `make test-regression` (`cargo test --test regression`).

mod communication_bugs;
mod communication_fixtures;
//! * `deployment_fixtures.rs` and `deployment_bugs.rs` do the same for the
//!   deployment patterns (sidecar, strangler fig, blue/green, canary,
//!   feature flags).
//!
//! Run with `make test-regression` (`cargo test --test regression`).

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
mod resilience_bugs;
mod resilience_fixtures;
mod observability_bugs;
mod observability_fixtures;
