//! Integration suite: the three levels used together, and the cache
//! service over real HTTP on 127.0.0.1 (port 0, so the OS picks a free
//! port).
//!
//! * [`http_service`]: every endpoint through `http::Server`: the read
//!   path (database, then L1, then L2 from another instance), writes that
//!   invalidate every other instance, negative caching and a created item,
//!   a lost invalidation bounded by the L1 TTL, an L2 node failure, request
//!   coalescing on a held database, and every error status.
//! * [`http_limits`]: what one client can take from the server: an endless
//!   header, a request that drips in, too many connections, a body that is
//!   too large, a handler that panics (raw sockets).
//! * [`metrics_http`]: `GET /metrics` in Prometheus text with per-level
//!   counters that match what the requests did, request ids and JSON log
//!   lines, and a small run of the HTTP load test.
//! * [`consistency`]: near-cache consistency with many threads (no
//!   instance ever goes back to an older version; every instance converges
//!   after the last write), the stale-read window measured on the
//!   simulation, and the L2 node failure runs.
//!
//! The HTTP tests wait for a state (callers queued on the database) by
//! polling, never by sleeping a fixed time, and never assert on speed (one
//! test plays a client that uploads slowly, and pauses for that);
//! TTLs are expired with `POST /admin/clock/advance`.
//!
//! Run with `make test-integration` or `cargo test --test integration`.
//!
//! Author: Animesh Kumar Dubey

mod consistency;
mod http_limits;
mod http_service;
mod metrics_http;
mod support;
