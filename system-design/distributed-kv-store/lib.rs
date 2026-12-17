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
//! * [`node`]: one node: versions, siblings, tombstones and hints, kept in
//!   its own storage engine.
//! * [`merkle`]: Merkle trees, to find differing key ranges cheaply.
//! * [`cluster`]: the read and write paths: quorum reads and writes with
//!   tunable R and W (and a consistency level per request), sloppy quorum
//!   with hinted handoff, read repair, anti-entropy between replicas, and
//!   nodes joining and leaving.
//!
//! Each node's storage engine is a log-structured merge tree:
//!
//! * [`wal`]: the write-ahead log, CRC-32 framed, with group commit and
//!   crash recovery that cuts a torn or corrupt last record.
//! * [`codec`]: the binary record format shared by the WAL and SSTables.
//! * [`sstable`]: immutable sorted tables with a sparse index and a
//!   [`bloom`] filter.
//! * [`engine`]: memtable, flushes, size-tiered or leveled compaction,
//!   tombstones with a grace period, and write, read and space
//!   amplification counters.
//!
//! Running it at scale:
//!
//! * [`failure`]: timeout and phi-accrual failure detectors.
//! * [`metrics`]: counters, gauges and latency histograms in Prometheus
//!   text, plus JSON log lines.
//! * [`loadsim`]: the discrete-event load simulation behind
//!   `make load-test`, the storage-engine benchmark, and a short real HTTP
//!   run. [`rng`] is its seeded random number generator.
//!
//! [`server`] puts a cluster behind a small HTTP/1.1 front end built on
//! `std::net::TcpListener` (see `cmd/kvserver`).
//!
//! ## Determinism
//!
//! There is no wall clock and no unseeded randomness in the store: placement
//! is a fixed hash ([`hash`]), ordering is causal (vector clocks), time is
//! virtual ([`cluster::Cluster::advance`]), and failures happen exactly when
//! a test calls [`cluster::Cluster::fail`] or [`cluster::Cluster::crash`].
//! Every golden file is therefore reproducible bit for bit. Only the HTTP
//! front end's latency metrics and the real HTTP load run read the wall
//! clock, and no test asserts on them.
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]

pub mod bloom;
pub mod cluster;
pub mod codec;
pub mod engine;
pub mod failure;
pub mod hash;
pub mod http;
pub mod loadsim;
pub mod merkle;
pub mod metrics;
pub mod node;
pub mod ring;
pub mod rng;
pub mod server;
pub mod sstable;
pub mod vclock;
pub mod wal;
