//! # bulkhead: isolating dependencies and tenants so one failure stays small
//!
//! A ship's hull is split into watertight compartments so one leak cannot
//! sink it. In a service the "water" is a slow dependency or a noisy tenant,
//! and what it floods is a shared resource: request threads, connections,
//! worker processes. This crate builds the isolation at three levels:
//!
//! * **Inside one process:** a semaphore bulkhead per dependency
//!   ([`bulkhead`] as a deterministic state machine, [`semaphore`] for real
//!   threads) and a thread-pool bulkhead ([`threadpool`]); a per-tenant cap
//!   ([`bulkhead::TenantLimiter`]); queue bounds and fast rejection.
//! * **How big:** Little's law and Erlang B for fixed pools, and adaptive
//!   limits (AIMD and a gradient limiter after Netflix's concurrency-limits)
//!   that learn the size from latency ([`limit`]).
//! * **Across a fleet:** cells and shuffle sharding, with the exact overlap
//!   probabilities and a tenant directory that rebalances and quarantines
//!   ([`shard`]); the consistency of a limit shared by many instances
//!   ([`global`]).
//!
//! [`server`] puts the per-dependency and per-tenant bulkheads in front of
//! three simulated dependencies behind a small HTTP/1.1 gateway on
//! `std::net::TcpListener` ([`http`]), with `GET /metrics` in the Prometheus
//! text format, including pool occupancy gauges ([`metrics`]).
//!
//! [`sim`] is the `make load-test` simulation on a virtual clock (one slow
//! dependency out of three, one noisy tenant out of 100; no bulkhead vs
//! fixed vs adaptive vs shuffle sharding) and [`loadtest`] a short real
//! HTTP run.
//!
//! ## Determinism
//!
//! Time in the simulations is virtual and randomness is a seeded
//! [`rng::SplitMix64`]; the logarithm used for random draws is built from
//! exactly specified floating-point operations, so every number in the
//! golden files is the same on every machine.
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]

pub mod bulkhead;
pub mod global;
pub mod http;
pub mod limit;
pub mod loadtest;
pub mod metrics;
pub mod rng;
pub mod semaphore;
pub mod server;
pub mod shard;
pub mod sim;
pub mod threadpool;
