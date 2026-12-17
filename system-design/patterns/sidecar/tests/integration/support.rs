//! Helpers shared by the integration tests: start the demo mesh on
//! 127.0.0.1:0 and call it.
//!
//! Author: Animesh Kumar Dubey

use serde_json::Value;
use sidecar::http::{send, Reply};
use sidecar::mesh::{Mesh, MeshOptions};
use sidecar::proxy::Clock;
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;

/// A mesh on OS-chosen ports with the default (system) clock.
pub fn mesh() -> Arc<Mesh> {
    mesh_with(MeshOptions::new("127.0.0.1:0"))
}

/// A mesh with these options (the address is forced to 127.0.0.1:0).
pub fn mesh_with(mut opts: MeshOptions) -> Arc<Mesh> {
    opts.front_addr = "127.0.0.1:0".into();
    let m = Arc::new(Mesh::start(opts).expect("start the mesh"));
    m.install_demo_admin();
    m
}

/// A mesh on a clock the test moves by hand.
pub fn mesh_on(clock: Clock) -> Arc<Mesh> {
    let mut o = MeshOptions::new("127.0.0.1:0");
    o.clock = clock;
    mesh_with(o)
}

/// Send a request with headers.
pub fn call(addr: SocketAddr, method: &str, target: &str, headers: &[(&str, &str)]) -> Reply {
    send(addr, method, target, headers, "").expect("request")
}

/// GET with no headers.
pub fn get(addr: SocketAddr, target: &str) -> Reply {
    call(addr, "GET", target, &[])
}

/// Parse a JSON body.
pub fn json(body: &str) -> Value {
    serde_json::from_str(body).unwrap_or_else(|e| panic!("bad JSON {body:?}: {e}"))
}

/// The value of response header `name` (lower case).
pub fn header<'a>(reply: &'a Reply, name: &str) -> Option<&'a str> {
    reply
        .1
        .iter()
        .find(|(k, _)| k == name)
        .map(|(_, v)| v.as_str())
}

/// Poll until `pred` holds (fails after about 20 s).
pub fn wait_until(what: &str, mut pred: impl FnMut() -> bool) {
    for _ in 0..2_000 {
        if pred() {
            return;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    panic!("never happened: {what}");
}

/// One sample of a metric with exactly these labels, as text.
pub fn sample(text: &str, series: &str) -> Option<u64> {
    text.lines()
        .find(|l| l.starts_with(series) && l[series.len()..].starts_with(' '))
        .and_then(|l| l.rsplit(' ').next()?.parse::<f64>().ok())
        .map(|v| v as u64)
}
