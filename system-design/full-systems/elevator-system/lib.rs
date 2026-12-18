//! # elevator_system: a group controller for a bank of elevators
//!
//! A full-system lesson: an elevator group in a 40-floor office tower,
//! designed the way a senior "design an elevator system" interview answer
//! would be, and then built and measured.
//!
//! * **The car** ([`car`], [`physics`]): a state machine (idle, moving,
//!   doors opening, open, closing, out of service, fire service) with
//!   safety invariants checked every step, driven along a trapezoidal
//!   speed profile with an energy model that includes the counterweight
//!   and regenerative braking.
//! * **The group** ([`sim`]): passengers, hall calls, car calls and
//!   destination requests stepped on a virtual clock; zoning into low-rise
//!   and high-rise banks; parking idle cars where demand is expected; car
//!   breakdowns, encoder faults, power loss and fire recall.
//! * **Dispatch** ([`dispatch`]): nearest car, collective control (LOOK),
//!   estimated time to destination with a cost function, destination
//!   dispatch, and closest-call-first with and without ageing (starvation).
//! * **Traffic** ([`traffic`]): up-peak, lunch, down-peak and interfloor
//!   patterns and a whole working day.
//! * **The control plane** ([`election`]): a primary and a standby
//!   controller sharing a lease with a fencing token, so two controllers
//!   never command the same car; the split-brain bug without fencing.
//! * **Many buildings** ([`fleet`]): a cloud service that partitions
//!   buildings over ingest nodes, ingests telemetry exactly once despite
//!   duplicates and reordering, and raises predictive-maintenance alerts.
//! * **Sizing** ([`capacity`]): the classic up-peak round-trip-time
//!   calculation and how many cars a building needs.
//! * **The service** ([`server`], [`http`], [`metrics`]): an HTTP API for
//!   hall calls, car calls, destination requests and status, with
//!   `GET /metrics` and JSON logs; [`study`] runs the comparisons and the
//!   full-day load test, [`loadtest`] a real HTTP run.
//!
//! ## Determinism
//!
//! Time is virtual (100 ms steps), randomness is a seeded
//! [`rng::SplitMix64`], and every calculation uses exactly specified
//! floating-point operations, so every number in the golden files is the
//! same on every machine.
//!
//! Author: Animesh Kumar Dubey

#![warn(missing_docs)]

pub mod capacity;
pub mod car;
pub mod dispatch;
pub mod election;
pub mod fleet;
pub mod http;
pub mod loadtest;
pub mod metrics;
pub mod physics;
pub mod rng;
pub mod server;
pub mod sim;
pub mod study;
pub mod traffic;
