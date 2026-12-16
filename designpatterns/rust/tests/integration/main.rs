//! Integration tests: several patterns working together.
//!
//! Each file covers one scenario from the spec:
//!
//! | File | Patterns |
//! |---|---|
//! | `gateway_resilience.rs` | API gateway → retry → circuit breaker → flaky backend |
//! | `saga_facade.rs` | saga steps driving the facade's subsystems |
//! | `outbox_observer.rs` | outbox relay → observer event bus → idempotent consumer |
//! | `command_state.rs` | command objects (with undo) driving the order state machine |
//! | `order_flow.rs` | factory method + decorator + strategy + builder in one flow |
//!
//! Run with `make test-integration` (`cargo test --test integration`).
//! There is no localhost-HTTP test in Rust: the standard library has no HTTP
//! server and the crate keeps zero runtime dependencies.

mod command_state;
mod gateway_resilience;
mod order_flow;
mod outbox_observer;
mod saga_facade;
