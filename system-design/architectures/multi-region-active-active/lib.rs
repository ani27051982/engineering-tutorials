//! # multi_region_active_active: three regions that all take writes
//!
//! A service deployed in three regions (ap-south, eu-west, us-east), each
//! serving reads and writes for its nearby users, replicating to the others
//! asynchronously, on a simulated wide-area network that can delay, drop
//! and partition messages:
//!
//! * **Routing** ([`router`]): latency-based and failover routing with
//!   health checks, a readiness gate for failback, drains for planned
//!   evacuation and client DNS caches with a TTL.
//! * **Replication** ([`geo`]): a log per region with sequence numbers,
//!   batched shipping with a window, acknowledgements and go-back-N
//!   retransmission, in-order apply (so the applied positions form a version
//!   vector), backlog and lag measured per link, log truncation and
//!   Merkle-tree anti-entropy ([`merkle`]) when a peer falls too far behind.
//! * **Conflicts** ([`store`], [`hlc`]): last writer wins on hybrid logical
//!   clocks (with the lost update it allows), CRDT counters and OR-sets that
//!   converge exactly, and per-key home regions ([`directory`]) that
//!   serialise writes by forwarding them.
//! * **Global uniqueness**: usernames claimed locally (broken), at a single
//!   home region, or by a majority of regions.
//! * **Sessions** ([`session`]): read-your-writes for a user whose requests
//!   bounce between regions, with a version-vector token.
//! * **Operations**: region crash and recovery, planned evacuation,
//!   failover of home regions with fencing (RPO and RTO measured), moving a
//!   user's home safely, and capacity planning ([`capacity`]).
//!
//! [`server`] is a small HTTP/1.1 service on `std::net::TcpListener`
//! ([`http`]) with `GET`/`PUT /kv/{key}`, counters, sets, username claims,
//! admin endpoints for faults and `GET /metrics` in the Prometheus text
//! format ([`metrics`]). [`sim`] is the `make load-test` simulation (a
//! region outage in the middle of the run) and [`loadtest`] a short real
//! HTTP run.
//!
//! ## Determinism
//!
//! Time is virtual, randomness is a seeded [`rng::SplitMix64`], and the
//! random draws use exactly specified floating-point operations, so every
//! number in the golden files is the same on every machine.
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]
// Three regions are indexed 0..N everywhere (arrays of per-region state);
// an index loop reads better than zipped iterators here.
#![allow(clippy::needless_range_loop)]

pub mod capacity;
pub mod directory;
pub mod geo;
pub mod hlc;
pub mod http;
pub mod loadtest;
pub mod merkle;
pub mod metrics;
pub mod net;
pub mod rng;
pub mod router;
pub mod server;
pub mod session;
pub mod sim;
pub mod store;
