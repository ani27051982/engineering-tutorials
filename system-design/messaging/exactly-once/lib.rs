//! # exactly_once: why exactly-once delivery is impossible, and how
//! exactly-once processing is built anyway
//!
//! A network can lose a message or its acknowledgement, and the sender
//! cannot tell which; so it must either resend (and risk a duplicate) or not
//! (and risk a loss). [`impossibility`] checks that for every sender
//! strategy. What real systems provide is exactly-once **processing**
//! (effectively-once): at-least-once delivery plus deduplication or an
//! atomic commit. This crate builds each piece:
//!
//! * [`broker`]: a partitioned log with producer ids, epochs and sequence
//!   numbers per partition (duplicates acknowledged, gaps refused, zombies
//!   fenced), transaction markers, the last stable offset,
//!   `read_committed` and `read_uncommitted`, group offsets, replication and
//!   failover;
//! * [`txn`]: the transaction coordinator (pid and epoch per
//!   `transactional.id`, two-phase commit with markers, recovery and
//!   timeouts);
//! * [`producer`]: at-most-once, at-least-once, idempotent and
//!   transactional producers;
//! * [`ledger`]: the payment ledger, one shard per input partition, with an
//!   inbox table written in the same local transaction as the balance
//!   change (or the input offset stored with the output), bounded or not;
//! * [`external`]: an external API (a card network, a mail provider) with
//!   idempotency keys;
//! * [`group`]: consumer groups, rebalancing, and where the dedupe state
//!   lives.
//!
//! [`pipeline`] is the payment-ledger service's core and [`server`] its
//! HTTP API on `std::net::TcpListener` ([`http`]) with `GET /metrics`
//! ([`metrics`]). [`sim`] is the `make load-test` simulation on a virtual
//! clock (every strategy under the same fault schedule) and [`loadtest`] a
//! short real HTTP run.
//!
//! ## Determinism
//!
//! Time in the simulations is virtual and randomness is a seeded
//! [`rng::SplitMix64`] or a hash of (seed, message, attempt), so every
//! strategy sees the same faults and every number in the golden files is
//! the same on every machine.
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]

pub mod broker;
pub mod external;
pub mod group;
pub mod http;
pub mod impossibility;
pub mod ledger;
pub mod loadtest;
pub mod metrics;
pub mod pipeline;
pub mod producer;
pub mod rng;
pub mod server;
pub mod sim;
pub mod txn;
