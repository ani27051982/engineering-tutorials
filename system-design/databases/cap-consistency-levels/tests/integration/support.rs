//! Helpers shared by the integration tests: start a key-value service on
//! 127.0.0.1:0 and call it.
//!
//! Author: Animesh Kumar Dubey

#![allow(dead_code)]

use cap_consistency_levels::cluster::ClusterConfig;
use cap_consistency_levels::http::{send, Server};
use cap_consistency_levels::server::KvService;
use serde_json::Value;
use std::net::SocketAddr;
use std::sync::Arc;

/// A running service.
pub struct Running {
    pub server: Server,
    pub svc: Arc<KvService>,
}

impl Running {
    /// The address to send requests to.
    pub fn addr(&self) -> SocketAddr {
        self.server.local_addr()
    }
}

/// The lesson's cluster without periodic anti-entropy, so tests see exactly
/// what hints and read repair do (anti-entropy is triggered explicitly).
pub fn quiet() -> ClusterConfig {
    ClusterConfig {
        anti_entropy_ms: None,
        ..ClusterConfig::two_regions()
    }
}

/// Start a service with `cfg` on 127.0.0.1:0.
pub fn start(cfg: ClusterConfig) -> Running {
    let svc = Arc::new(KvService::new(cfg));
    let server = Server::start("127.0.0.1:0", svc.clone().handler()).expect("bind 127.0.0.1:0");
    Running { server, svc }
}

/// Send a request; returns (status, headers, body).
pub fn req(addr: SocketAddr, method: &str, target: &str) -> (u16, Vec<(String, String)>, String) {
    send(addr, method, target, &[], "").expect("request")
}

/// Parse a JSON body.
pub fn parse(body: &str) -> Value {
    serde_json::from_str(body).unwrap_or_else(|e| panic!("bad JSON {body:?}: {e}"))
}

/// PUT a value; returns (status, JSON body).
pub fn put(addr: SocketAddr, target: &str, value: &str) -> (u16, Value) {
    let (s, _, b) = send(addr, "PUT", target, &[], value).expect("request");
    (s, parse(&b))
}

/// GET; returns (status, JSON body).
pub fn get(addr: SocketAddr, target: &str) -> (u16, Value) {
    let (s, _, b) = req(addr, "GET", target);
    (s, parse(&b))
}

/// POST an admin action; panics unless it answers 200.
pub fn admin(addr: SocketAddr, target: &str) -> Value {
    let (s, _, b) = req(addr, "POST", target);
    assert_eq!(s, 200, "{target}: {b}");
    parse(&b)
}

/// The value of response header `name` (lower case).
pub fn header<'a>(headers: &'a [(String, String)], name: &str) -> Option<&'a str> {
    headers
        .iter()
        .find(|(k, _)| k == name)
        .map(|(_, v)| v.as_str())
}

/// The value of an unlabelled or exactly-labelled metric line.
pub fn metric(text: &str, series: &str) -> u64 {
    text.lines()
        .find_map(|l| l.strip_prefix(series).and_then(|r| r.strip_prefix(' ')))
        .unwrap_or_else(|| panic!("no metric {series}"))
        .trim()
        .parse::<f64>()
        .expect("number") as u64
}
