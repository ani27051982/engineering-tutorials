//! # sidecar: a service-mesh proxy next to every app, and what it costs
//!
//! A sidecar is a second process in the same pod as the app. Every request
//! into the app and every call out of it goes through the sidecar, which
//! adds what each team would otherwise write in every language: workload
//! identity, routing with service discovery, retries with a budget,
//! timeouts, outlier detection, metrics, access logs and trace ids. This
//! crate builds one, and then measures its price.
//!
//! * **The data plane:** [`proxy`] is the sidecar (inbound and outbound on
//!   one HTTP/1.1 listener, admin endpoints, `GET /metrics`), built from
//!   [`identity`] (a signed identity header checked with a shared key, the
//!   stand-in for mTLS, with staged key rotation and an authz policy),
//!   [`outbound`] (routing, round robin, retries with a budget, outlier
//!   ejection, as a pure state machine), [`trace`] (W3C `traceparent`) and
//!   [`lifecycle`] (startup and shutdown ordering).
//! * **The control plane:** [`config`] (versioned snapshots and deltas, the
//!   ACK/NACK protocol, last good config kept) and [`controlplane`] (full
//!   vs incremental push, scoped config, sharding the push work).
//! * **The price:** [`cost`] (latency per hop, memory per pod, sidecar vs
//!   node proxy) and [`sim`], the `make load-test` simulation on a virtual
//!   clock: 1,000 pods, a config rollout, one bad endpoint.
//!
//! [`app`] holds the two demo apps (orders and inventory), [`mesh`] wires
//! them with four sidecars and the control plane in one process, and
//! [`loadtest`] runs real HTTP through it. [`http`], [`metrics`], [`rng`]
//! and [`crypto`] are the small std-only building blocks.
//!
//! ## Determinism
//!
//! Time in the simulations is virtual and randomness is a seeded
//! [`rng::SplitMix64`]; the logarithm used for random draws is built from
//! exactly specified floating-point operations, so every number in the
//! golden files is the same on every machine. The sidecar takes its clock
//! as a parameter, so tests move time by hand.
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]

pub mod app;
pub mod config;
pub mod controlplane;
pub mod cost;
pub mod crypto;
pub mod http;
pub mod identity;
pub mod lifecycle;
pub mod loadtest;
pub mod mesh;
pub mod metrics;
pub mod outbound;
pub mod proxy;
pub mod rng;
pub mod sim;
pub mod trace;
