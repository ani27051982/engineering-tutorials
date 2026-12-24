//! # cost_aware_eviction: what to throw out when misses cost different things
//!
//! A cache that only counts hits treats a row that is rebuilt in 1 ms like a
//! report that takes 2 s, and a 200 byte object like a 200 KB one. This crate
//! puts five eviction policies behind one trait and measures what each is
//! worth in object hits, byte hits, database time saved, bytes written to
//! flash and locks per hit.
//!
//! * **The interface** ([`policy`]): a read is split in a shared and an
//!   exclusive part, so "a hit needs no lock" is visible in the types.
//! * **The policies**: [`lru`] and [`tinylfu`] (W-TinyLFU) as reference
//!   points, [`sieve`] and [`s3fifo`] built from FIFO queues ([`list`]), and
//!   [`gdsf`], which weighs reads by rebuild cost and size.
//! * **Two tiers** ([`tier`], [`flash`]): what leaves memory is offered to a
//!   simulated flash tier with admission rules and a daily write budget.
//! * **Measuring** ([`trace`], [`sim`], [`recovery`]): seeded traces, a
//!   replay on a virtual clock, and the failure test (a large scan, the loss
//!   of the flash tier).
//! * **The service** ([`server`], [`db`], [`http`], [`metrics`],
//!   [`loadtest`]): the same cache over HTTP in front of a simulated
//!   database, with `GET /metrics`.
//!
//! Every random choice is seeded ([`rng`]) and simulated time is an injected
//! clock, so every number in the golden files is the same on every machine.
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]

pub mod db;
pub mod flash;
pub mod gdsf;
pub mod http;
pub mod list;
pub mod loadtest;
pub mod lru;
pub mod metrics;
pub mod policy;
pub mod recovery;
pub mod rng;
pub mod s3fifo;
pub mod server;
pub mod sieve;
pub mod sim;
pub mod tier;
pub mod tinylfu;
pub mod trace;
