//! # multi_level_cache: L1 near caches, an L2 cluster and the database
//!
//! A read-heavy service with 50 application instances usually has two
//! caches in front of its database: a small in-process cache in each
//! instance (L1: microseconds, but 50 copies) and a shared distributed
//! cache (L2: a network hop, one copy, survives deploys). This crate builds
//! both and the hard parts between them:
//!
//! * **L1** ([`l1`]): bounded, with plain LRU, segmented LRU or W-TinyLFU
//!   admission ([`sketch`] is TinyLFU's frequency sketch), a short TTL with
//!   jitter, versioned entries and negative entries. [`lru`] is the list
//!   every cache is built from.
//! * **L2** ([`l2`]): a simulated cache cluster partitioned with consistent
//!   hashing, replicated, with node failures, a failure detector, read
//!   repair and flush on rejoin.
//! * **L3** ([`db`]): the database, with row versions and commit history.
//! * **Between them**: pub/sub invalidation with lost and delayed messages
//!   ([`bus`]), request coalescing ([`coalesce`]), and the read and write
//!   paths ([`fleet`]).
//! * **Sizing** ([`mattson`]): hit-ratio curves for every size in one pass
//!   (Mattson's stack algorithm), per level.
//!
//! [`server`] is a small HTTP/1.1 service on `std::net::TcpListener`
//! ([`http`]) with `GET /items/{id}`, `PUT /items/{id}`, admin endpoints to
//! kill L2 nodes and lose invalidations, and `GET /metrics` per level in the
//! Prometheus text format ([`metrics`]). [`sim`] is the `make load-test`
//! simulation on a virtual clock (50 instances, Zipf keys; L2 only vs
//! L1 + L2 vs L1 + L2 with an admission filter) and [`loadtest`] a short
//! real HTTP run.
//!
//! ## Determinism
//!
//! Time in the simulations and examples is virtual and randomness is a
//! seeded [`rng::SplitMix64`]; the logarithm and exponential used for random
//! draws and the Zipf table are built from exactly specified floating-point
//! operations, so every number in the golden files is the same on every
//! machine.
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]

pub mod bus;
pub mod coalesce;
pub mod db;
pub mod fleet;
pub mod http;
pub mod l1;
pub mod l2;
pub mod loadtest;
pub mod lru;
pub mod mattson;
pub mod metrics;
pub mod rng;
pub mod server;
pub mod sim;
pub mod sketch;
