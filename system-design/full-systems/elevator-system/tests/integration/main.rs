//! Integration suite: the elevator service over real HTTP on 127.0.0.1
//! (port 0, so the OS picks a free port).
//!
//! * [`http_api`]: every endpoint, idempotent destination requests, hall
//!   and car calls, and every error status.
//! * [`faults`]: operator actions through the API: a breakdown with its
//!   calls moved to other cars, a controller crash and takeover, a sensor
//!   fault, fire recall and power loss; passengers still arrive exactly
//!   once and no safety invariant breaks.
//! * [`observability`]: `GET /metrics` in Prometheus text, request ids on
//!   responses and in the JSON log lines, and a small HTTP load run.
//!
//! The service's clock is stopped (`speed 0`) and moved with
//! `POST /v1/admin/clock/advance`, so the tests are deterministic and never
//! depend on how fast the machine is.
//!
//! Run with `make test-integration` or `cargo test --test integration`.
//!
//! Author: Animesh Kumar Dubey

mod faults;
mod http_api;
mod limits;
mod observability;
mod support;
