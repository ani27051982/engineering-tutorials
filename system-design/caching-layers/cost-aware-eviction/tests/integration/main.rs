//! Integration suite: the cache service over real HTTP on 127.0.0.1 (port
//! 0, so the OS picks a free one), and the failure test.
//!
//! * [`http_service`]: every endpoint; an item on its way through memory,
//!   flash and the database; a write that drops it from both tiers; metrics,
//!   request ids and log lines checked against what the requests did.
//! * [`failure`]: a large scan and the loss of the flash tier, over HTTP
//!   and on the virtual clock.
//! * [`limits`]: slow, greedy and broken clients, over raw sockets.
//!
//! No test asserts on speed, except that a cache hit must not wait for
//! another item's slow query.
//!
//! Run with `make test-integration` or `cargo test --test integration`.
//!
//! Author: Animesh Kumar Dubey

mod failure;
mod http_service;
mod limits;
mod support;
