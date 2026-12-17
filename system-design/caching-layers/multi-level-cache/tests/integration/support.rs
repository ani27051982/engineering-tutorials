//! Helpers shared by the integration tests: start a cache service on
//! 127.0.0.1:0 and call it.
//!
//! Author: Animesh Kumar Dubey

use multi_level_cache::fleet::FleetConfig;
use multi_level_cache::http::{send, Server};
use multi_level_cache::server::{default_fleet, CacheService};
use serde_json::Value;
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

/// A running service.
pub struct Running {
    pub server: Server,
    pub svc: Arc<CacheService>,
}

impl Running {
    /// The address to send requests to.
    pub fn addr(&self) -> SocketAddr {
        self.server.local_addr()
    }
}

/// The default fleet: 4 instances, L1 W-TinyLFU of 1,000 (TTL 10 s), L2 of
/// 3 nodes with 2 copies.
pub fn test_config() -> FleetConfig {
    default_fleet()
}

/// Start a service with `cfg` on 127.0.0.1:0.
pub fn start(cfg: FleetConfig) -> Running {
    let svc = Arc::new(CacheService::new(cfg));
    let server = Server::start("127.0.0.1:0", svc.clone().handler()).expect("bind 127.0.0.1:0");
    Running { server, svc }
}

/// Send a request; returns (status, headers, body).
pub fn req(addr: SocketAddr, method: &str, target: &str) -> (u16, Vec<(String, String)>, String) {
    send(addr, method, target, &[], "").expect("request")
}

/// Send a request with a body.
pub fn req_body(addr: SocketAddr, method: &str, target: &str, body: &str) -> (u16, String) {
    let (s, _, b) = send(addr, method, target, &[], body).expect("request");
    (s, b)
}

/// Parse a JSON body.
pub fn parse(body: &str) -> Value {
    serde_json::from_str(body).unwrap_or_else(|e| panic!("bad JSON {body:?}: {e}"))
}

/// GET and parse the JSON body.
pub fn get_json(addr: SocketAddr, target: &str) -> (u16, Value) {
    let (status, _, body) = req(addr, "GET", target);
    (status, parse(&body))
}

/// Read item `id` on `instance`: (status, version, source).
pub fn read(addr: SocketAddr, id: u64, instance: usize) -> (u16, u64, String) {
    let (s, v) = get_json(addr, &format!("/items/{id}?instance={instance}"));
    (
        s,
        v["version"].as_u64().unwrap_or(0),
        v["source"].as_str().unwrap_or("").to_string(),
    )
}

/// Write item `id` from `instance`; returns the new version.
pub fn write(addr: SocketAddr, id: u64, instance: usize, value: &str) -> u64 {
    let (s, b) = req_body(
        addr,
        "PUT",
        &format!("/items/{id}?instance={instance}"),
        value,
    );
    assert_eq!(s, 200, "{b}");
    parse(&b)["version"].as_u64().unwrap()
}

/// Poll until `pred` holds (fails after ~20 s).
pub fn wait_until(what: &str, mut pred: impl FnMut() -> bool) {
    for _ in 0..2_000 {
        if pred() {
            return;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    panic!("never reached: {what}");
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
