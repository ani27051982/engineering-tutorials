//! Helpers shared by the integration tests: start the ledger service on
//! 127.0.0.1:0 and call it.
//!
//! Author: Animesh Kumar Dubey

use exactly_once::http::{send, Reply, Server};
use exactly_once::server::Service;
use serde_json::Value;
use std::net::SocketAddr;
use std::sync::Arc;

/// A running service.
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

/// Start a service with 4 partitions and 2 sink instances on 127.0.0.1:0.
pub fn start() -> Running {
    let service = Arc::new(Service::new(4, 2));
    let server = Server::start("127.0.0.1:0", service.clone().handler()).expect("bind 127.0.0.1:0");
    Running { server, service }
}

/// Send a request with no body.
pub fn req(addr: SocketAddr, method: &str, target: &str) -> Reply {
    send(addr, method, target, &[], "").expect("request")
}

/// A payment body.
pub fn body(id: &str, account: &str, cents: i64) -> String {
    format!("{{\"payment_id\":\"{id}\",\"account\":\"{account}\",\"amount_cents\":{cents}}}")
}

/// POST /payments, with an Idempotency-Key when `key` is set.
pub fn pay(addr: SocketAddr, key: Option<&str>, body: &str) -> (u16, Vec<(String, String)>, Value) {
    let headers: Vec<(&str, &str)> = key
        .map(|k| vec![("Idempotency-Key", k)])
        .unwrap_or_default();
    let (s, h, b) = send(addr, "POST", "/payments", &headers, body).expect("request");
    let v = serde_json::from_str(&b).unwrap_or_else(|e| panic!("bad JSON {b:?}: {e}"));
    (s, h, v)
}

/// GET and parse the JSON body.
pub fn get_json(addr: SocketAddr, target: &str) -> (u16, Value) {
    let (status, _, body) = req(addr, "GET", target);
    let json = serde_json::from_str(&body).unwrap_or_else(|e| panic!("bad JSON {body:?}: {e}"));
    (status, json)
}

/// An account's balance.
pub fn balance(addr: SocketAddr, account: &str) -> i64 {
    get_json(addr, &format!("/accounts/{account}")).1["balance_cents"]
        .as_i64()
        .expect("balance")
}

/// The value of response header `name` (lower case).
pub fn header<'a>(headers: &'a [(String, String)], name: &str) -> Option<&'a str> {
    headers
        .iter()
        .find(|(k, _)| k == name)
        .map(|(_, v)| v.as_str())
}
