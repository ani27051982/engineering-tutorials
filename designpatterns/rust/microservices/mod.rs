//! Microservice patterns, simulated in-process so they can be tested
//! deterministically: an API gateway, a circuit breaker, retry with backoff,
//! an orchestrated saga and a transactional outbox, plus the resilience
//! lessons bulkhead, rate limiter, timeout, fallback and health check.
//! an orchestrated saga and a transactional outbox, plus the data patterns
//! database per service, CQRS, event sourcing, idempotent consumer and dead
//! letter queue.

pub mod apigateway;
pub mod bulkhead;
pub mod circuitbreaker;
pub mod fallback;
pub mod healthcheck;
pub mod cqrs;
pub mod databaseperservice;
pub mod deadletterqueue;
pub mod eventsourcing;
pub mod idempotentconsumer;
pub mod outbox;
pub mod ratelimiter;
pub mod retry;
pub mod saga;
pub mod timeout;
