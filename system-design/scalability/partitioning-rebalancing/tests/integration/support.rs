//! Helpers shared by the integration tests: start the service on
//! 127.0.0.1:0 and call it.
//!
//! Author: Animesh Kumar Dubey

use partitioning_rebalancing::cluster::ClusterConfig;
use partitioning_rebalancing::http::{send, Server};
use partitioning_rebalancing::planner::RebalanceConfig;
use partitioning_rebalancing::server::{Service, ServiceConfig};
use serde_json::Value;
use std::net::SocketAddr;
use std::sync::Arc;
use std::thread::JoinHandle;
use std::time::Duration;

/// A running service with its background rebalancer.
pub struct Running {
    pub server: Server,
    pub service: Arc<Service>,
    background: Option<JoinHandle<()>>,
}

impl Running {
    /// The address to send requests to.
    pub fn addr(&self) -> SocketAddr {
        self.server.local_addr()
    }
}

impl Drop for Running {
    fn drop(&mut self) {
        self.service.stop();
        if let Some(h) = self.background.take() {
            let _ = h.join();
        }
    }
}

/// A small, fast config: 4 nodes, 16 partitions, 400 preloaded keys, an
/// unthrottled rebalancer with small chunks.
pub fn test_config() -> ServiceConfig {
    ServiceConfig {
        nodes: 4,
        cluster: ClusterConfig {
            partitions: 16,
            ..ClusterConfig::default()
        },
        rebalance: RebalanceConfig {
            chunk_bytes: 4 * 1024,
            bytes_per_s: None,
            ..RebalanceConfig::default()
        },
        preload_keys: 400,
        preload_value_bytes: 100,
        flip_delay_ms: 1,
        tick_ms: 20,
    }
}

/// Start the service with `cfg` on 127.0.0.1:0, rebalancer running.
pub fn start(cfg: ServiceConfig) -> Running {
    let service = Arc::new(Service::new(cfg).expect("valid config"));
    let background = Some(service.spawn_background());
    let server = Server::start_with(
        "127.0.0.1:0",
        service.clone().handler(),
        service.clone().refusal_handler(),
    )
    .expect("bind 127.0.0.1:0");
    Running {
        server,
        service,
        background,
    }
}

/// Send a request; returns (status, headers, body).
pub fn req(
    addr: SocketAddr,
    method: &str,
    target: &str,
    body: &str,
) -> (u16, Vec<(String, String)>, String) {
    send(addr, method, target, &[], body).expect("request")
}

/// Send a request with headers.
pub fn req_h(
    addr: SocketAddr,
    method: &str,
    target: &str,
    headers: &[(&str, &str)],
    body: &str,
) -> (u16, Vec<(String, String)>, String) {
    send(addr, method, target, headers, body).expect("request")
}

/// GET and parse the JSON body.
pub fn get_json(addr: SocketAddr, target: &str) -> (u16, Value) {
    let (status, _, body) = req(addr, "GET", target, "");
    let json = serde_json::from_str(&body).unwrap_or_else(|e| panic!("bad JSON {body:?}: {e}"));
    (status, json)
}

/// Poll `target` until `pred` holds for its JSON (fails after ~30 s).
pub fn wait_json(addr: SocketAddr, target: &str, pred: impl Fn(&Value) -> bool) -> Value {
    for _ in 0..3_000 {
        let (_, v) = get_json(addr, target);
        if pred(&v) {
            return v;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    panic!(
        "{target} never reached the state: {}",
        get_json(addr, target).1
    );
}

/// Wait until the rebalancer has nothing pending or running.
pub fn wait_idle(addr: SocketAddr) -> Value {
    wait_json(addr, "/rebalance", |v| v["idle"] == true)
}

/// The value of response header `name` (lower case).
pub fn header<'a>(headers: &'a [(String, String)], name: &str) -> Option<&'a str> {
    headers
        .iter()
        .find(|(k, _)| k == name)
        .map(|(_, v)| v.as_str())
}

/// One node's entry in `/stats`.
pub fn node_stats(addr: SocketAddr, node: &str) -> Value {
    let (_, v) = get_json(addr, "/stats");
    v["nodes"]
        .as_array()
        .unwrap()
        .iter()
        .find(|n| n["node"] == node)
        .cloned()
        .unwrap_or_else(|| panic!("no node {node} in /stats"))
}
