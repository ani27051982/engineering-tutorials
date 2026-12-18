//! Helpers shared by the integration tests: start a geo service on
//! 127.0.0.1:0 and call it.
//!
//! Author: Animesh Kumar Dubey

#![allow(dead_code)]

use multi_region_active_active::geo::{Config, Strategy};
use multi_region_active_active::http::{send, Server};
use multi_region_active_active::server::GeoService;
use serde_json::Value;
use std::net::SocketAddr;
use std::sync::Arc;

/// A running service.
pub struct Running {
    pub server: Server,
    pub svc: Arc<GeoService>,
}

impl Running {
    /// The address to send requests to.
    pub fn addr(&self) -> SocketAddr {
        self.server.local_addr()
    }
}

/// Start a service with `cfg` on 127.0.0.1:0.
pub fn start(cfg: Config) -> Running {
    let svc = Arc::new(GeoService::new(cfg));
    let server = Server::start("127.0.0.1:0", svc.clone().handler()).expect("bind 127.0.0.1:0");
    Running { server, svc }
}

/// The lesson's defaults with `s`.
pub fn lesson(s: Strategy) -> Config {
    Config::lesson(s)
}

/// Send a request; returns (status, headers, body).
pub fn req(addr: SocketAddr, method: &str, target: &str) -> (u16, Vec<(String, String)>, String) {
    send(addr, method, target, &[], "").expect("request")
}

/// Parse a JSON body.
pub fn parse(body: &str) -> Value {
    serde_json::from_str(body).unwrap_or_else(|e| panic!("bad JSON {body:?}: {e}"))
}

/// Send with an optional session token; returns (status, token, JSON body).
pub fn call(
    addr: SocketAddr,
    method: &str,
    target: &str,
    body: &str,
    token: Option<&str>,
) -> (u16, String, Value) {
    let headers: Vec<(&str, &str)> = token
        .map(|t| vec![("X-Session-Token", t)])
        .unwrap_or_default();
    let (s, h, b) = send(addr, method, target, &headers, body).expect("request");
    let tok = header(&h, "x-session-token").unwrap_or("").to_string();
    (s, tok, parse(&b))
}

/// PUT a value; returns (status, token, JSON body).
pub fn put(addr: SocketAddr, target: &str, value: &str) -> (u16, String, Value) {
    call(addr, "PUT", target, value, None)
}

/// GET; returns (status, JSON body).
pub fn get(addr: SocketAddr, target: &str) -> (u16, Value) {
    let (s, _, v) = call(addr, "GET", target, "", None);
    (s, v)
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
