//! Integration suite: the pieces used together, and the ledger service over
//! real HTTP on 127.0.0.1 (port 0, so the OS picks a free port).
//!
//! * [`http_service`]: every endpoint through `http::Server`: payments with
//!   and without an `Idempotency-Key`, replays, conflicts, already-applied
//!   resubmits, each one-shot fault, failover, rebalance, the aborted
//!   transaction demo, and every error status; concurrent clients sending
//!   the same payment.
//! * [`metrics_http`]: `GET /metrics` in Prometheus text, request ids and
//!   JSON log lines, and a small run of the HTTP load test.
//! * [`faults`]: the fault schedule on the simulation: what each strategy
//!   loses and duplicates, and the sweeps.
//!
//! No test sleeps a fixed time or asserts on speed.
//!
//! Run with `make test-integration` or `cargo test --test integration`.
//!
//! Author: Animesh Kumar Dubey

mod faults;
mod http_service;
mod metrics_http;
mod support;
