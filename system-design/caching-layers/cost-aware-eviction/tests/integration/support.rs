//! Helpers shared by the integration tests.
//!
//! Author: Animesh Kumar Dubey

use cost_aware_eviction::flash::{Admission, FlashConfig};
use cost_aware_eviction::http::{header, send, Headers, Server};
use cost_aware_eviction::metrics::read_metric;
use cost_aware_eviction::policy::PolicyKind;
use cost_aware_eviction::server::{CacheService, ServiceConfig};
use serde_json::Value;
use std::sync::Arc;

/// A service on 127.0.0.1 with a free port.
pub struct Running {
    pub server: Server,
    pub service: Arc<CacheService>,
}

/// Start `cfg`.
pub fn start(cfg: &ServiceConfig) -> Running {
    let service = Arc::new(CacheService::new(cfg));
    let server = Server::start("127.0.0.1:0", service.clone().handler()).expect("bind");
    Running { server, service }
}

/// A small service: 1,000 bytes of memory, 10,000 of flash that takes
/// everything.
pub fn small(policy: PolicyKind) -> ServiceConfig {
    ServiceConfig {
        policy,
        memory_bytes: 1_000,
        flash: Some(FlashConfig {
            capacity: 10_000,
            admission: Admission::All,
            budget_per_day: None,
            remember: 1_000,
        }),
        wait_for_db: false,
    }
}

impl Running {
    /// Send a request; `(status, headers, body)`.
    pub fn call(&self, method: &str, target: &str, body: &str) -> (u16, Headers, String) {
        send(self.server.addr(), method, target, &[], body).expect("request")
    }

    /// Read item `id`; the tier that answered.
    pub fn read(&self, id: u64) -> String {
        let (status, headers, _) = self.call("GET", &format!("/items/{id}"), "");
        assert_eq!(status, 200, "GET /items/{id}");
        let source = header(&headers, "x-cache-source");
        source.expect("X-Cache-Source").to_string()
    }

    /// Write `size` bytes to item `id` with this rebuild cost.
    pub fn write(&self, id: u64, size: usize, cost_us: u64) -> Value {
        let target = format!("/items/{id}?cost_us={cost_us}");
        let (status, _, body) = self.call("PUT", &target, &"x".repeat(size));
        assert_eq!(status, 200, "PUT {target}: {body}");
        serde_json::from_str(&body).expect("JSON")
    }

    /// GET a JSON page.
    pub fn json(&self, target: &str) -> Value {
        serde_json::from_str(&self.call("GET", target, "").2).expect("JSON")
    }

    /// One metric, summed over the series whose labels contain `filter`.
    pub fn metric(&self, name: &str, filter: &str) -> f64 {
        read_metric(&self.call("GET", "/metrics", "").2, name, filter)
    }
}
