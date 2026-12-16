//! Microservice patterns, simulated in-process so they can be tested
//! deterministically: an API gateway, a circuit breaker, retry with backoff,
//! an orchestrated saga and a transactional outbox.

pub mod apigateway;
pub mod circuitbreaker;
pub mod outbox;
pub mod retry;
pub mod saga;
