//! # designpatterns
//!
//! Teaching implementations of the classic Gang-of-Four design patterns and of
//! microservice communication, resilience, data, deployment and observability
//! patterns, written in plain Rust with no runtime dependencies.
//!
//! The module tree mirrors the folder tree, and the folder names are identical
//! in all six languages of this repository:
//!
//! | Module | Patterns |
//! |---|---|
//! | [`creational`] | singleton, factorymethod, abstractfactory, builder, prototype |
//! | [`structural`] | adapter, decorator, facade, proxy, bridge, composite, flyweight |
//! | [`behavioral`] | strategy, observer, command, state, chainofresponsibility, iterator, mediator, memento, templatemethod, visitor, interpreter |
//! | [`microservices`] | apigateway, servicediscovery, apicomposition, backendforfrontend, pubsub, circuitbreaker, retry, bulkhead, ratelimiter, timeout, fallback, healthcheck, saga, outbox, databaseperservice, cqrs, eventsourcing, idempotentconsumer, deadletterqueue, sidecar, stranglerfig, bluegreen, canary, featureflags, distributedtracing, logaggregation, correlationid |
//!
//! Every microservice pattern is in-process and deterministic: time and
//! sleeping are *injected* (see [`microservices::circuitbreaker::Clock`] and
//! [`microservices::retry::Sleeper`]) so tests never wait on a real clock.
//!
//! Author: Animesh Kumar Dubey

pub mod behavioral;
pub mod creational;
pub mod microservices;
pub mod structural;
