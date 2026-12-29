//! Integration suite: the bulkheads used together, and the gateway over
//! real HTTP on 127.0.0.1 (port 0, so the OS picks a free port).
//!
//! * [`http_service`]: every endpoint of the gateway through `http::Server`:
//!   a hung dependency filling its pool and queue while the others keep
//!   answering, tenant caps, call timeouts, a dependency made slow, and
//!   every error status.
//! * [`metrics_http`]: `GET /metrics` in Prometheus text with pool
//!   occupancy gauges, request ids and log lines over real HTTP, and a
//!   small run of the HTTP load test.
//! * [`hostile_clients`]: requests that break the rules, sent over raw
//!   sockets (endless heads, unclear lengths, dripping bytes, too many
//!   connections).
//! * [`isolation`]: the failure scenarios on the simulation (a slow
//!   dependency, a noisy tenant, a poisoned tenant, a retry storm) and the
//!   consistency of a shared limit.
//!
//! The HTTP tests wait for a state (pool full, callers queued) by polling
//! `/pools`, never by sleeping a fixed time, and never assert on speed.
//!
//! Run with `make test-integration` or `cargo test --test integration`.
//!
//! Author: Animesh Kumar Dubey

mod hostile_clients;
mod http_service;
mod isolation;
mod metrics_http;
mod support;
