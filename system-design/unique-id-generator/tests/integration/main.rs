//! Integration suite: the generators used together, and the ID service over
//! real HTTP on 127.0.0.1 (port 0, so the OS picks a free port).
//!
//! * [`generators_together`]: the four schemes side by side on one clock;
//!   Snowflake workers sharing a millisecond; the segment allocator over
//!   the ticket pair through outages.
//! * [`http_service`]: every endpoint of `IdService` through
//!   `http::Server`, concurrent clients, a clock step, ticket outages and
//!   every error status.
//!
//! Time is a [`idgen::clock::FakeClock`] and randomness a seeded
//! [`idgen::rng::SplitMix64`], so nothing here sleeps or depends on timing.
//!
//! Run with `make test-integration` or `cargo test --test integration`.
//!
//! Author: Animesh Kumar Dubey

mod generators_together;
mod http_service;
mod support;
