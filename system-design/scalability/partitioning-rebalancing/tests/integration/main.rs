//! Integration suite: the partitioned store over real HTTP on 127.0.0.1
//! (port 0, so the OS picks a free port), and the failure scenarios on the
//! virtual clock.
//!
//! * [`http_service`]: every endpoint of the service through
//!   `http::Server`: the gateway, the node endpoints answering `421 MOVED`
//!   and `503`, adding a node and decommissioning one while keys are
//!   written, and every error status.
//! * [`http_limits`]: raw requests the HTTP layer must refuse, keys that
//!   must stay different, limits on connections and on the admin API.
//! * [`metrics_http`]: `GET /metrics` in Prometheus text with per-node and
//!   rebalance gauges, request ids and JSON log lines, and a small run of
//!   the HTTP load test.
//! * [`faults`]: failures injected on the cluster state machine and the
//!   simulation: a node crash during a move, a lease that runs out, a
//!   partition cut off, the target of a move dying, the unfenced flip.
//! * [`random_search`]: seeded random joins, drains, crashes and network
//!   cuts at any step of a move, with writes going on.
//!
//! The HTTP tests wait for a state (rebalancer idle, node declared dead) by
//! polling, never by sleeping a fixed time, and never assert on speed.
//!
//! Run with `make test-integration` or `cargo test --test integration`.
//!
//! Author: Animesh Kumar Dubey

mod faults;
mod http_limits;
mod http_service;
mod metrics_http;
mod random_search;
mod support;
