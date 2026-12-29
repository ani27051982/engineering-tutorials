//! Integration suite: the engine, the router and the service used
//! together, and the service over real HTTP on 127.0.0.1 (port 0, so the OS
//! picks a free port).
//!
//! * [`http_service`]: every endpoint through `http::Server`: local writes
//!   and reads from each location, session tokens across regions, counters,
//!   sets and usernames, a region crash with client failover and failback,
//!   a partition, a safe home move, concurrent clients, every error
//!   status, and requests that must change nothing (a name through /kv, a
//!   bad link change, an impossible move).
//! * [`http_limits`]: raw bytes on the socket: endless lines, unclear
//!   lengths, cut and slow requests, too many connections, a panic.
//! * [`metrics_http`]: `GET /metrics` in Prometheus text with request
//!   counts by operation, region and outcome that match what the requests
//!   did, local and remote latency histograms, replication backlog and lag
//!   gauges during a partition, bounded labels, request ids and JSON log
//!   lines, and a small run of the HTTP load test.
//! * [`geo_behaviour`]: properties across many seeds: every strategy
//!   converges after random partitions, crashes and loss; CRDT counters
//!   never lose an acknowledged increment; links that reorder still
//!   converge; the session token never returns an older write; a crash's
//!   stranded writes are replayed when the region returns; home regions
//!   apply every acknowledged increment once or report it void, through
//!   moves in a row, dying forwarders and failovers; a claimed name has one
//!   owner; remembered requests hold no large values; how long catching up
//!   after a cut takes.
//!
//! Nothing waits on the wall clock: the regions' virtual clock is moved
//! with `POST /admin/clock/advance` (or `Geo::advance`), and no test
//! asserts on speed. (One HTTP test lets a 200 ms deadline pass.)
//!
//! Run with `make test-integration` or `cargo test --test integration`.
//!
//! Author: Animesh Kumar Dubey

mod geo_behaviour;
mod http_limits;
mod http_service;
mod metrics_http;
mod support;
