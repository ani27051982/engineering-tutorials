//! Microservice patterns, simulated in-process so they can be tested
//! deterministically: an API gateway, a circuit breaker, retry with backoff,
//! an orchestrated saga and a transactional outbox, plus
//! - resilience: bulkhead, rate limiter, timeout, fallback and health check;
//! - data: database per service, CQRS, event sourcing, idempotent consumer
//!   and dead letter queue;
//! - communication: service discovery, API composition, backend for frontend
//!   and publish-subscribe;
//! - deployment: sidecar, strangler fig, blue/green, canary release and
//!   feature flags;
//! - observability: distributed tracing, log aggregation and correlation ids.
//!
//! Author: Animesh Kumar Dubey

pub mod apicomposition;
pub mod apigateway;
pub mod backendforfrontend;
pub mod bluegreen;
pub mod bulkhead;
pub mod canary;
pub mod circuitbreaker;
pub mod correlationid;
pub mod cqrs;
pub mod databaseperservice;
pub mod deadletterqueue;
pub mod distributedtracing;
pub mod eventsourcing;
pub mod fallback;
pub mod featureflags;
pub mod healthcheck;
pub mod idempotentconsumer;
pub mod logaggregation;
pub mod outbox;
pub mod pubsub;
pub mod ratelimiter;
pub mod retry;
pub mod saga;
pub mod servicediscovery;
pub mod sidecar;
pub mod stranglerfig;
pub mod timeout;
