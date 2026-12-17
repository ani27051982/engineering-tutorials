//! Microservice patterns, simulated in-process so they can be tested
//! deterministically: an API gateway, a circuit breaker, retry with backoff,
//! an orchestrated saga and a transactional outbox, plus the resilience
//! lessons bulkhead, rate limiter, timeout, fallback and health check.
//! an orchestrated saga and a transactional outbox, plus the data patterns
//! database per service, CQRS, event sourcing, idempotent consumer and dead
//! letter queue.
//! an orchestrated saga and a transactional outbox, plus the communication
//! patterns service discovery, API composition, backend for frontend and
//! publish-subscribe.
//! an orchestrated saga, a transactional outbox, and the deployment patterns
//! sidecar, strangler fig, blue/green, canary release and feature flags.
//! an orchestrated saga, a transactional outbox, and the observability trio of
//! distributed tracing, log aggregation and correlation ids.

pub mod apicomposition;
pub mod apigateway;
pub mod bulkhead;
pub mod backendforfrontend;
pub mod circuitbreaker;
pub mod fallback;
pub mod healthcheck;
pub mod cqrs;
pub mod databaseperservice;
pub mod deadletterqueue;
pub mod eventsourcing;
pub mod idempotentconsumer;
pub mod bluegreen;
pub mod canary;
pub mod circuitbreaker;
pub mod featureflags;
pub mod correlationid;
pub mod distributedtracing;
pub mod logaggregation;
pub mod outbox;
pub mod ratelimiter;
pub mod retry;
pub mod saga;
pub mod timeout;
pub mod pubsub;
pub mod retry;
pub mod saga;
pub mod servicediscovery;
pub mod sidecar;
pub mod stranglerfig;
