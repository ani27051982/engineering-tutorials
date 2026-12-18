//! Integration suite: the store, the checker and the service used
//! together, and the service over real HTTP on 127.0.0.1 (port 0, so the
//! OS picks a free port).
//!
//! * [`http_service`]: every endpoint through `http::Server`: writes and
//!   reads at every level from both regions, a partition (first a timeout
//!   while the failure detector has not noticed, then fail-fast refusals for
//!   QUORUM in the minority while ONE is accepted), healing and
//!   convergence, a crashed node and hinted handoff, session tokens over
//!   HTTP, concurrent clients, and every error status.
//! * [`metrics_http`]: `GET /metrics` in Prometheus text with request
//!   counts by operation, level and outcome that match what the requests
//!   did, latency histograms per level, hints and repairs after a
//!   partition, bounded labels, request ids and JSON log lines, and a small
//!   run of the HTTP load test.
//! * [`consistency`]: the guarantees across many seeded runs: R + W > N by
//!   enumeration and by running every pair of levels, QUORUM histories under
//!   partitions and crashes always linearizable and ONE's not, vector-clock
//!   siblings and CRDT merges across a partition, sloppy quorum handoff,
//!   the hint window, and rebalancing when a node joins.
//!
//! Nothing waits on the wall clock: the cluster's virtual clock is moved
//! with `POST /admin/clock/advance` (or `Cluster::advance`), and no test
//! asserts on speed.
//!
//! Run with `make test-integration` or `cargo test --test integration`.
//!
//! Author: Animesh Kumar Dubey

mod consistency;
mod http_service;
mod metrics_http;
mod support;
