//! Integration suite: the sidecar over real HTTP on 127.0.0.1 (port 0, so
//! the OS picks every port), and the failure scenarios on the simulation.
//!
//! * [`mesh_http`]: the demo mesh (orders and three inventory replicas, each
//!   behind its sidecar): identity and authz, a spoofed peer header,
//!   routing and round robin, retries to another replica, outlier ejection
//!   and its end (on a manual clock), the trace id through the whole chain,
//!   config pushes ACKed and NACKed over HTTP, `/metrics`, access logs and
//!   a small HTTP load run.
//! * [`lifecycle_http`]: the two ordering bugs over real HTTP: the app that
//!   calls out before its sidecar is ready, and the sidecar that exits
//!   before its app has drained; and the fix for each.
//! * [`wire`]: what passes through a sidecar byte for byte, and what a
//!   caller must not get past it, over raw sockets.
//! * [`failures`]: failure injection on the virtual clock (a black-hole
//!   endpoint, the control plane down, a retry storm, a slow config push),
//!   the consistency anomaly of a non-atomic config apply, and key rotation.
//!
//! The HTTP tests wait for a state by polling, never by sleeping a fixed
//! time, and never assert on speed.
//!
//! Run with `make test-integration` or `cargo test --test integration`.
//!
//! Author: Animesh Kumar Dubey

mod failures;
mod lifecycle_http;
mod mesh_http;
mod support;
mod wire;
