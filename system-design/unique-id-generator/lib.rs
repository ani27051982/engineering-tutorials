//! # idgen: generating unique IDs without a single counter
//!
//! A single database sequence hands out 1, 2, 3, ... but becomes a
//! bottleneck and a single point of failure once many machines need IDs.
//! This crate implements the four families of answers used in practice, each
//! as a small module with its trade-offs explained in the docs:
//!
//! * [`snowflake`]: 64-bit IDs from a timestamp, a machine number and a
//!   per-millisecond sequence (Twitter's Snowflake). Roughly time-ordered,
//!   no coordination at runtime, but each machine needs a unique number and
//!   a clock that does not run backwards.
//! * [`uuid`]: 128-bit UUIDs, version 4 (random) and version 7 (Unix time in
//!   milliseconds followed by random bits, RFC 9562), formatted as text.
//! * [`ulid`]: 128-bit ULIDs (48-bit time + 80 random bits) written in
//!   Crockford base32, monotonic inside one millisecond.
//! * [`ticket`]: Flickr-style ticket servers (two databases handing out odd
//!   and even numbers) and segment allocation, where a client takes a whole
//!   range of IDs per database round trip.
//!
//! [`server`] puts all of them behind a small HTTP/1.1 service built on
//! `std::net::TcpListener` (see `cmd/idserver`), with `GET /metrics` in the
//! Prometheus text format ([`metrics`]).
//!
//! ## Running it at scale
//!
//! * [`node`]: a Snowflake node with a configurable bit layout, four
//!   clock-rollback strategies (refuse, wait, borrow, spare worker) and a
//!   lease fence on its worker number.
//! * [`lease`]: worker numbers leased from a coordination store, with
//!   renewal, jittered retries, fencing tokens and timestamp fencing.
//! * [`fleet`]: many nodes in several datacenters behind a router; scaling
//!   in and out; k-sortedness across nodes.
//! * [`loadsim`]: the `make load-test` simulation on a virtual clock and a
//!   short real HTTP run.
//!
//! ## Determinism
//!
//! Time and randomness are injected: every generator takes a [`clock::Clock`]
//! and/or a [`rng::Rng`]. Tests use [`clock::FakeClock`] and a seeded
//! [`rng::SplitMix64`], so every ID in the golden files is reproducible.
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]

pub mod clock;
pub mod fleet;
pub mod http;
pub mod lease;
pub mod loadsim;
pub mod metrics;
pub mod node;
pub mod rng;
pub mod server;
pub mod snowflake;
pub mod ticket;
pub mod ulid;
pub mod uuid;
