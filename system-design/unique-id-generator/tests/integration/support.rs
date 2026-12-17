//! Helpers shared by the integration tests: start a service on 127.0.0.1:0
//! with a fake clock, and call it.
//!
//! Author: Animesh Kumar Dubey

use idgen::clock::FakeClock;
use idgen::http::{send, Server};
use idgen::rng::{Rng, SplitMix64};
use idgen::server::{IdService, ServiceConfig};
use idgen::snowflake::TUTORIAL_EPOCH_MS;
use serde_json::Value;
use std::net::SocketAddr;
use std::sync::Arc;

/// A running service and the handles a test needs to drive it.
pub struct Running {
    pub server: Server,
    pub service: Arc<IdService>,
    pub clock: Arc<FakeClock>,
}

impl Running {
    /// The address to send requests to.
    pub fn addr(&self) -> SocketAddr {
        self.server.local_addr()
    }
}

/// Start an ID service for (datacenter, worker) whose clock reads one day
/// after the tutorial epoch. Random sources are seeded 1, 2, 3, ... so every
/// run makes the same UUIDs and ULIDs.
pub fn start(datacenter: u64, worker: u64, segment_size: u64) -> Running {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 86_400_000));
    let mut seed = 0;
    let service = Arc::new(
        IdService::new(ServiceConfig {
            clock: clock.clone(),
            rng: Box::new(move || {
                seed += 1;
                Box::new(SplitMix64::new(seed)) as Box<dyn Rng>
            }),
            epoch_ms: TUTORIAL_EPOCH_MS,
            datacenter,
            worker,
            segment_size,
        })
        .expect("valid node numbers"),
    );
    let server = Server::start("127.0.0.1:0", service.clone().handler()).expect("bind 127.0.0.1:0");
    Running {
        server,
        service,
        clock,
    }
}

/// GET `target`; returns (status, headers, parsed JSON body).
pub fn get(addr: SocketAddr, target: &str) -> (u16, Vec<(String, String)>, Value) {
    let (status, headers, body) = send(addr, "GET", target, &[], "").expect("request");
    let json = serde_json::from_str(&body).unwrap_or_else(|e| panic!("bad JSON {body:?}: {e}"));
    (status, headers, json)
}

/// The `ids` array of a 200 response, as strings.
pub fn ids(addr: SocketAddr, target: &str) -> Vec<String> {
    let (status, _, body) = get(addr, target);
    assert_eq!(status, 200, "{target}: {body}");
    body["ids"]
        .as_array()
        .expect("ids array")
        .iter()
        .map(|v| v.as_str().expect("IDs are JSON strings").to_string())
        .collect()
}

/// The value of response header `name` (lower case).
pub fn header<'a>(headers: &'a [(String, String)], name: &str) -> Option<&'a str> {
    headers
        .iter()
        .find(|(k, _)| k == name)
        .map(|(_, v)| v.as_str())
}
