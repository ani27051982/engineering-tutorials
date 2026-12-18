//! # partitioning_rebalancing: spreading data over nodes and moving it safely
//!
//! A dataset too big or too busy for one machine is cut into partitions and
//! spread over nodes. Two questions decide whether that works at scale:
//! *where does a key live* (and how much moves when nodes come and go), and
//! *how do you move a partition while it is serving traffic* without losing
//! a write. This crate answers both with code you can run:
//!
//! * **Where keys live:** hash mod N, consistent hashing with and without
//!   virtual nodes, rendezvous (highest random weight) hashing, jump hash,
//!   fixed partitions far more numerous than nodes ([`schemes`]), and range
//!   partitions that split by size and by load and merge when cold
//!   ([`range`]). Each is measured for keys moved, load skew and lookup cost.
//! * **Moving data online:** a placement driver with a versioned routing
//!   table, per-partition epochs, leases and synchronous replication
//!   ([`cluster`]); snapshot copy, log catch-up, a short write freeze and an
//!   atomic, fenced ownership flip; clients that get `MOVED` and refresh.
//! * **When and how much to move:** a planner that makes the fewest moves,
//!   re-replicates after a failure, drains a node, transfers leadership and
//!   reacts to hot spots with hysteresis, plus a bandwidth throttle
//!   ([`planner`]).
//! * **What partitioning costs elsewhere:** local versus global secondary
//!   indexes ([`index`]), cross-partition transactions and scans
//!   ([`crossop`]), and a celebrity hot key split into sub-keys ([`hotkey`]).
//!
//! [`server`] runs the store behind a small HTTP/1.1 service on
//! `std::net::TcpListener` ([`http`]) with `GET /metrics` in the Prometheus
//! text format and JSON logs ([`metrics`]). [`sim`] is the `make load-test`
//! simulation on a virtual clock (a node added at 20 s, a node dying at
//! 40 s) and [`loadtest`] a short real HTTP run.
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

pub mod cluster;
pub mod crossop;
pub mod hotkey;
pub mod http;
pub mod index;
pub mod loadtest;
pub mod metrics;
pub mod planner;
pub mod range;
pub mod rng;
pub mod schemes;
pub mod server;
pub mod sim;
