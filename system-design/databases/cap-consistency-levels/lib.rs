//! # cap_consistency_levels: tunable consistency, CAP and PACELC, measured
//!
//! A replicated key-value store (Dynamo and Cassandra style) on a simulated
//! network that can partition, delay and drop messages, with a consistency
//! level chosen per request, and a checker that says what each level
//! actually guaranteed:
//!
//! * **The store** ([`cluster`]): 5 replicas in 2 regions (3 in us-east, 2
//!   in eu-west), placed on a consistent-hash ring ([`ring`]); ONE, QUORUM,
//!   ALL and LOCAL_QUORUM per request ([`quorum`] proves which pairs
//!   overlap); fail-fast or timeout when replicas are unreachable; blocking
//!   read repair, hinted handoff, sloppy quorums and Merkle-tree
//!   anti-entropy ([`merkle`]).
//! * **Conflicts** ([`version`], [`crdt`]): last-writer-wins timestamps,
//!   vector clocks with siblings, and CRDTs (G-counter, OR-set) that merge.
//! * **The network** ([`net`]): latency per region pair (a 74 ms
//!   cross-region round trip), jitter, loss, slow links, partitions,
//!   crashes and a failure detector that sees them late.
//! * **The checker** ([`checker`]): linearizability of register histories
//!   (a Wing and Gong search with memoisation, Knossos-style handling of
//!   timed-out writes), plus read-your-writes, monotonic reads, causal
//!   consistency and stale reads.
//! * **Sessions** ([`session`]): those guarantees rebuilt on an eventually
//!   consistent store with a client-side version token.
//!
//! [`server`] is a small HTTP/1.1 service on `std::net::TcpListener`
//! ([`http`]) with `GET`/`PUT /kv/{key}?cl=...`, `POST /admin/partition` and
//! `GET /metrics` in the Prometheus text format ([`metrics`]). [`sim`] is the
//! `make load-test` simulation (a 10 s partition between the regions, every
//! consistency level) and [`loadtest`] a short real HTTP run.
//!
//! ## Determinism
//!
//! Time is virtual, randomness is a seeded [`rng::SplitMix64`], and the
//! random draws use exactly specified floating-point operations, so every
//! number in the golden files is the same on every machine.
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]

pub mod checker;
pub mod cluster;
pub mod crdt;
pub mod http;
pub mod loadtest;
pub mod merkle;
pub mod metrics;
pub mod net;
pub mod quorum;
pub mod ring;
pub mod rng;
pub mod server;
pub mod session;
pub mod sim;
pub mod version;
