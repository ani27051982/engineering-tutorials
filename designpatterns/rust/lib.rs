//! # designpatterns
//!
//! Teaching implementations of the classic Gang-of-Four design patterns and a
//! handful of microservice resilience/consistency patterns, written in plain
//! Rust with no runtime dependencies.
//!
//! The module tree mirrors the folder tree, and the folder names are identical
//! in all six languages of this repository:
//!
//! | Module | Patterns |
//! |---|---|
//! | [`creational`] | singleton, factorymethod, builder, prototype |
//! | [`structural`] | adapter, decorator, facade, proxy |
//! | [`behavioral`] | strategy, observer, command, state |
//! | [`microservices`] | apigateway, circuitbreaker, retry, saga, outbox |
//!
//! Every microservice pattern is in-process and deterministic: time and
//! sleeping are *injected* (see [`microservices::circuitbreaker::Clock`] and
//! [`microservices::retry::Sleeper`]) so tests never wait on a real clock.

pub mod behavioral;
pub mod creational;
pub mod microservices;
pub mod structural;
