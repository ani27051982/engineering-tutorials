//! Helpers shared by the integration tests: start a gateway on 127.0.0.1:0
//! and call it.
//!
//! Author: Animesh Kumar Dubey

use bulkhead::http::{send, Server};
use bulkhead::server::{Gateway, GatewayConfig};
use serde_json::Value;
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

/// A running gateway.
pub struct Running {
    pub server: Server,
    pub gateway: Arc<Gateway>,
}

impl Running {
    /// The address to send requests to.
    pub fn addr(&self) -> SocketAddr {
        self.server.local_addr()
    }
}

/// A config whose dependencies answer at once: pools a and b of 8, c of 4,
/// each with 2 waiting places, a long queue wait (so a queued caller waits
/// until the test releases it) and a 30 s call timeout.
pub fn test_config() -> GatewayConfig {
    let mut cfg = GatewayConfig::default();
    for d in &mut cfg.deps {
        d.latency_ms = 0;
        d.max_waiting = 2;
        d.limit = if d.name == "c" { 4 } else { 8 };
    }
    cfg.max_wait_ms = 30_000;
    cfg.call_timeout_ms = 30_000;
    cfg
}

/// Start a gateway with `cfg` on 127.0.0.1:0.
pub fn start(cfg: GatewayConfig) -> Running {
    let gateway = Arc::new(Gateway::new(cfg));
    let server = Server::start("127.0.0.1:0", gateway.clone().handler()).expect("bind 127.0.0.1:0");
    Running { server, gateway }
}

/// Send a request; returns (status, headers, body).
pub fn req(addr: SocketAddr, method: &str, target: &str) -> (u16, Vec<(String, String)>, String) {
    send(addr, method, target, &[], "").expect("request")
}

/// GET and parse the JSON body.
pub fn get_json(addr: SocketAddr, target: &str) -> (u16, Value) {
    let (status, _, body) = req(addr, "GET", target);
    let json = serde_json::from_str(&body).unwrap_or_else(|e| panic!("bad JSON {body:?}: {e}"));
    (status, json)
}

/// One pool's entry in `/pools`.
pub fn pool(addr: SocketAddr, name: &str) -> Value {
    let (_, v) = get_json(addr, "/pools");
    v["pools"]
        .as_array()
        .unwrap()
        .iter()
        .find(|p| p["pool"] == name)
        .cloned()
        .expect("pool")
}

/// Poll `/pools` until `pred` holds for pool `name` (fails after ~20 s).
pub fn wait_pool(addr: SocketAddr, name: &str, pred: impl Fn(&Value) -> bool) -> Value {
    for _ in 0..2_000 {
        let p = pool(addr, name);
        if pred(&p) {
            return p;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    panic!("pool {name} never reached the state: {}", pool(addr, name));
}

/// The value of response header `name` (lower case).
pub fn header<'a>(headers: &'a [(String, String)], name: &str) -> Option<&'a str> {
    headers
        .iter()
        .find(|(k, _)| k == name)
        .map(|(_, v)| v.as_str())
}
