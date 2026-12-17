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
//! `std::net::TcpListener` (see `cmd/idserver`).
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
pub mod http;
pub mod rng;
pub mod server;
pub mod snowflake;
pub mod ticket;
pub mod ulid;
pub mod uuid;
