//! # kvstore: a Dynamo-style key-value store in one process
//!
//! Amazon's Dynamo paper (2007) combined a handful of techniques into a
//! store that stays writable while machines fail. This crate builds each of
//! them as a small module and runs them on a simulated cluster whose nodes
//! the tests can crash, recover and wipe:
//!
//! * [`ring`]: partitioning with a consistent-hash ring and virtual nodes;
//!   a key's preference list is its N replicas.
//! * [`vclock`]: vector clocks, to tell a newer version from a concurrent
//!   one, so concurrent writes become siblings instead of lost updates.
//! * [`node`]: one node's storage (versions, siblings, tombstones, hints).
//! * [`merkle`]: Merkle trees, to find differing key ranges cheaply.
//! * [`cluster`]: the read and write paths: quorum reads and writes with
//!   tunable R and W, sloppy quorum with hinted handoff, read repair, and
//!   anti-entropy between replicas.
//!
//! [`server`] puts a cluster behind a small HTTP/1.1 front end built on
//! `std::net::TcpListener` (see `cmd/kvserver`).
//!
//! ## Determinism
//!
//! There is no wall clock and no randomness anywhere: placement is a fixed
//! hash ([`hash`]), ordering is causal (vector clocks), and failures happen
//! exactly when a test calls [`cluster::Cluster::fail`]. Every golden file
//! is therefore reproducible bit for bit.
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]

pub mod cluster;
pub mod hash;
pub mod http;
pub mod merkle;
pub mod node;
pub mod ring;
pub mod server;
pub mod vclock;
