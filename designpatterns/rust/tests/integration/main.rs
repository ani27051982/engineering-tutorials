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
//! | `resilience_path.rs` | rate limiter → bulkhead → timeout (deadline) → fallback, health check on the bulkhead |
//! | `fallback_breaker.rs` | fallback over retry → circuit breaker, health check on the breaker |
//! | `order_flow.rs` | factory method + decorator + strategy + builder in one flow |
//! | `themed_file_browser.rs` | composite + abstract factory + observer |
//! | `remote_events.rs` | bridge + observer |
//! | `forest_map.rs` | flyweight + composite |
//! | `order_flow_data_patterns.rs` | database per service → event sourcing → dead letter queue → idempotent consumer → CQRS view |
//! | `outbox_dead_letter_queue.rs` | outbox relay → work queue with dead letter queue → idempotent consumer |
//! | `bff_discovery_composition.rs` | API gateway → mobile BFF → service discovery + API composition → pub/sub |
//! | `release_pipeline.rs` | strangler fig → sidecar → feature flag → canary (auto rollback) → blue/green |
//! | `strangler_gateway_breaker.rs` | API gateway → strangler fig → circuit breaker, then rollback to legacy |
//! | `observability_stack.rs` | correlation id + distributed tracing + log aggregation across gateway → orders → payments |
//! | `saga_observability.rs` | saga steps and compensations traced, correlated and logged |
//!
//! Run with `make test-integration` (`cargo test --test integration`).
//! There is no localhost-HTTP test in Rust: the standard library has no HTTP
//! server and the crate keeps zero runtime dependencies.

mod chain_iterator;
mod chat_memento;
mod bff_discovery_composition;
mod command_state;
mod forest_map;
mod cart_report_export;
mod command_state;
mod expression_rules;
mod fallback_breaker;
mod gateway_resilience;
mod memento_command;
mod observability_stack;
mod order_flow;
mod order_flow_data_patterns;
mod outbox_dead_letter_queue;
mod outbox_observer;
mod remote_events;
mod resilience_path;
mod saga_facade;
mod themed_file_browser;
mod release_pipeline;
mod saga_facade;
mod strangler_gateway_breaker;
mod saga_observability;
