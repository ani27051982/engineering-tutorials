//! Helpers shared by the integration tests: start the service on
//! 127.0.0.1:0 with its clock stopped, and call it.
//!
//! Author: Animesh Kumar Dubey

use elevator_system::http::{send, Server};
use elevator_system::server::{Service, ServiceConfig};
use serde_json::Value;
use std::net::SocketAddr;
use std::sync::Arc;

/// A running service (clock stopped; tests advance it).
pub struct Running {
    pub server: Server,
    pub service: Arc<Service>,
}

impl Running {
    /// The address to send requests to.
    pub fn addr(&self) -> SocketAddr {
        self.server.local_addr()
    }
}

/// Start the default building on 127.0.0.1:0 with the clock stopped.
pub fn start() -> Running {
    start_with(ServiceConfig {
        speed: 0.0,
        ..ServiceConfig::default()
    })
}

/// Start with `cfg` on 127.0.0.1:0.
pub fn start_with(cfg: ServiceConfig) -> Running {
    let service = Arc::new(Service::new(cfg));
    let server = Server::start_with(
        "127.0.0.1:0",
        service.clone().handler(),
        service.clone().refuser(),
    )
    .expect("bind 127.0.0.1:0");
    Running { server, service }
}

/// Send a request; return (status, headers, body).
pub fn call(
    r: &Running,
    method: &str,
    target: &str,
    headers: &[(&str, &str)],
    body: &str,
) -> (u16, Vec<(String, String)>, String) {
    send(r.addr(), method, target, headers, body).expect("request")
}

/// Send and parse the JSON body.
pub fn json(
    r: &Running,
    method: &str,
    target: &str,
    headers: &[(&str, &str)],
    body: &str,
) -> (u16, Value) {
    let (s, _, b) = call(r, method, target, headers, body);
    (
        s,
        serde_json::from_str(&b).unwrap_or_else(|e| panic!("{target}: {e}: {b}")),
    )
}

/// Move the virtual clock forward.
pub fn advance(r: &Running, seconds: f64) {
    let (s, _, b) = call(
        r,
        "POST",
        "/v1/admin/clock/advance",
        &[],
        &format!("{{\"seconds\":{seconds}}}"),
    );
    assert_eq!(s, 200, "{b}");
}

/// A destination request with an idempotency key; returns the body.
pub fn request(r: &Running, key: &str, from: u32, to: u32) -> Value {
    let (s, v) = json(
        r,
        "POST",
        "/v1/destination-requests",
        &[("Idempotency-Key", key)],
        &format!("{{\"from\":{from},\"to\":{to}}}"),
    );
    assert!(s == 202 || s == 200, "{s} {v}");
    v
}

/// The building status.
pub fn status(r: &Running) -> Value {
    json(r, "GET", "/v1/status", &[], "").1
}

/// Advance in steps until every request is delivered (at most `limit_s`
/// virtual seconds).
pub fn until_all_arrived(r: &Running, limit_s: f64) -> Value {
    let mut waited = 0.0;
    loop {
        let st = status(r);
        if st["pending"] == 0 {
            return st;
        }
        assert!(waited < limit_s, "still pending after {limit_s} s: {st}");
        advance(r, 10.0);
        waited += 10.0;
    }
}
