//! Helpers shared by the integration tests.
//!
//! Author: Animesh Kumar Dubey

use kvstore::cluster::{Cluster, Config};
use kvstore::http::{send, Server};
use kvstore::server::KvService;
use serde_json::Value;
use std::net::SocketAddr;
use std::sync::Arc;

/// The five nodes every test uses.
pub const NODES: [&str; 5] = ["a", "b", "c", "d", "e"];

/// A seeded pseudo-random sequence (SplitMix64) so "random" workloads are
/// the same on every run.
pub struct Seeded(u64);

impl Seeded {
    pub fn new(seed: u64) -> Self {
        Seeded(seed)
    }

    pub fn below(&mut self, n: u64) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        (z ^ (z >> 31)) % n
    }
}

/// Every replica of `key` that is up holds the same versions.
pub fn replicas_agree(c: &Cluster, key: &str) -> bool {
    let held: Vec<_> = c
        .preference_list(key)
        .iter()
        .filter_map(|n| c.node(n).filter(|n| n.is_up()).map(|n| n.versions(key)))
        .collect();
    held.windows(2).all(|w| w[0] == w[1])
}

/// A running front end over a fresh five-node cluster.
pub struct Running {
    pub server: Server,
    pub service: Arc<KvService>,
}

impl Running {
    pub fn addr(&self) -> SocketAddr {
        self.server.local_addr()
    }
}

/// Start the HTTP front end on 127.0.0.1:0.
pub fn start(cfg: Config) -> Running {
    let service = Arc::new(KvService::new(Cluster::new(cfg, &NODES).unwrap()));
    let server = Server::start("127.0.0.1:0", service.clone().handler()).expect("bind 127.0.0.1:0");
    Running { server, service }
}

/// One request; returns (status, X-Context header if any, JSON body).
pub fn call(
    addr: SocketAddr,
    method: &str,
    target: &str,
    context: Option<&str>,
    body: &str,
) -> (u16, Option<String>, Value) {
    let headers: Vec<(&str, &str)> = context.map(|c| vec![("X-Context", c)]).unwrap_or_default();
    let (status, hdrs, text) = send(addr, method, target, &headers, body).expect("request");
    let ctx = hdrs
        .iter()
        .find(|(k, _)| k == "x-context")
        .map(|(_, v)| v.clone());
    let json = serde_json::from_str(&text).unwrap_or_else(|e| panic!("bad JSON {text:?}: {e}"));
    (status, ctx, json)
}
