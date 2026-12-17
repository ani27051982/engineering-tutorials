//! The second half of `make load-test`: a short real HTTP run through the
//! demo mesh on `127.0.0.1:0`, measuring what the sidecars add.
//!
//! The same `clients` threads send `per_client` requests on three paths:
//!
//! | Path | What it crosses |
//! |---|---|
//! | `direct` | client -> inventory app (no proxy) |
//! | `mesh hop` | client -> orders sidecar (outbound: route, pick, sign) -> inventory sidecar (inbound: verify, authz) -> inventory app |
//! | `full chain` | client -> orders sidecar (inbound) -> orders app -> orders sidecar (outbound) -> inventory sidecar -> inventory app |
//!
//! Timings depend on the machine, so only correctness is checked: every
//! request answered 200, the sidecars' `/metrics` count exactly what the
//! clients sent, and every inventory replica was used.
//!
//! Author: Animesh Kumar Dubey

use crate::http::send;
use crate::mesh::{Mesh, MeshOptions};
use crate::metrics::Histogram;
use std::net::SocketAddr;
use std::sync::Arc;
use std::thread;
use std::time::Instant;

/// One path's numbers.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PathRun {
    /// `direct`, `mesh hop` or `full chain`.
    pub path: &'static str,
    /// Requests sent.
    pub requests: u64,
    /// `200` answers.
    pub ok: u64,
    /// Anything else.
    pub errors: u64,
    /// Requests per second.
    pub req_per_s: u64,
    /// Client-side latency, microseconds.
    pub p50_us: u64,
    /// 95th percentile.
    pub p95_us: u64,
    /// 99th percentile.
    pub p99_us: u64,
}

/// What the HTTP run measured.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HttpRun {
    /// One entry per path.
    pub paths: Vec<PathRun>,
    /// Outbound requests the orders sidecar counted with status 200.
    pub outbound_ok: u64,
    /// Inbound requests the orders sidecar counted with status 200.
    pub orders_inbound_ok: u64,
    /// Inbound 200s counted by all inventory sidecars.
    pub inventory_inbound_ok: u64,
    /// Requests each inventory replica's app served.
    pub per_replica: Vec<u64>,
}

impl HttpRun {
    /// All 200, metrics agree with the clients, every replica used.
    pub fn is_correct(&self) -> bool {
        let get = |p: &str| self.paths.iter().find(|r| r.path == p).map_or(0, |r| r.ok);
        let (hop, chain) = (get("mesh hop"), get("full chain"));
        self.paths
            .iter()
            .all(|p| p.errors == 0 && p.ok == p.requests)
            && self.outbound_ok == hop + chain
            && self.orders_inbound_ok == chain
            && self.inventory_inbound_ok == hop + chain
            && self.per_replica.iter().all(|&n| n > 0)
    }

    /// p50 of a path, microseconds.
    pub fn p50(&self, path: &str) -> u64 {
        self.paths
            .iter()
            .find(|r| r.path == path)
            .map_or(0, |r| r.p50_us)
    }
}

/// Sum the samples of one metric whose label set contains every filter.
pub fn metric_sum(text: &str, name: &str, filters: &[&str]) -> u64 {
    text.lines()
        .filter(|l| l.starts_with(name) && l[name.len()..].starts_with('{'))
        .filter(|l| filters.iter().all(|f| l.contains(f)))
        .filter_map(|l| l.rsplit(' ').next()?.parse::<f64>().ok())
        .sum::<f64>() as u64
}

type Target = (SocketAddr, &'static str, Vec<(String, String)>);

fn run_path(
    name: &'static str,
    clients: usize,
    per_client: usize,
    target: Target,
) -> std::io::Result<PathRun> {
    let hist = Arc::new(Histogram::fine_us());
    let target = Arc::new(target);
    let started = Instant::now();
    let handles: Vec<_> = (0..clients)
        .map(|c| {
            let hist = hist.clone();
            let target = target.clone();
            thread::spawn(move || {
                let (addr, prefix, headers) = &*target;
                let hdrs: Vec<(&str, &str)> = headers
                    .iter()
                    .map(|(k, v)| (k.as_str(), v.as_str()))
                    .collect();
                let mut ok = 0u64;
                for i in 0..per_client {
                    let t0 = Instant::now();
                    let r = send(
                        *addr,
                        "GET",
                        &format!("{prefix}{}", c * per_client + i),
                        &hdrs,
                        "",
                    );
                    hist.observe(t0.elapsed().as_micros() as u64);
                    if matches!(r, Ok((200, _, _))) {
                        ok += 1;
                    }
                }
                ok
            })
        })
        .collect();
    let mut ok = 0;
    for h in handles {
        ok += h
            .join()
            .map_err(|_| std::io::Error::other("client panicked"))?;
    }
    let elapsed = started.elapsed();
    let requests = (clients * per_client) as u64;
    let (p50, p95, p99) = hist.percentiles();
    Ok(PathRun {
        path: name,
        requests,
        ok,
        errors: requests - ok,
        req_per_s: (requests as f64 / elapsed.as_secs_f64().max(1e-9)) as u64,
        p50_us: p50,
        p95_us: p95,
        p99_us: p99,
    })
}

/// Run the three paths one after another on a fresh mesh.
pub fn http_run(clients: usize, per_client: usize) -> std::io::Result<HttpRun> {
    let mesh = Mesh::start(MeshOptions::new("127.0.0.1:0"))?;
    let front = mesh.addr();
    let app0 = mesh.inventory[0].app_addr();
    let token = mesh.frontend_token(3_600_000);
    let paths = vec![
        run_path(
            "direct",
            clients,
            per_client,
            (app0, "/inventory/items/", vec![]),
        )?,
        run_path(
            "mesh hop",
            clients,
            per_client,
            (front, "/outbound/inventory/items/", vec![]),
        )?,
        run_path(
            "full chain",
            clients,
            per_client,
            (
                front,
                "/orders/",
                vec![(crate::identity::IDENTITY_HEADER.to_string(), token)],
            ),
        )?,
    ];
    let orders = mesh.orders.render_metrics();
    let mut inventory_inbound_ok = 0;
    for r in &mesh.inventory {
        inventory_inbound_ok += metric_sum(
            &r.sidecar.render_metrics(),
            "sidecar_requests_total",
            &["direction=\"inbound\"", "status=\"200\""],
        );
    }
    let direct_per_replica0 = paths[0].ok;
    let per_replica: Vec<u64> = mesh
        .inventory
        .iter()
        .enumerate()
        .map(|(i, r)| r.state.requests.get() - if i == 0 { direct_per_replica0 } else { 0 })
        .collect();
    Ok(HttpRun {
        paths,
        outbound_ok: metric_sum(
            &orders,
            "sidecar_requests_total",
            &["direction=\"outbound\"", "status=\"200\""],
        ),
        orders_inbound_ok: metric_sum(
            &orders,
            "sidecar_requests_total",
            &["direction=\"inbound\"", "status=\"200\""],
        ),
        inventory_inbound_ok,
        per_replica,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn metric_sum_matches_every_filter() {
        let t = "x_total{direction=\"inbound\",status=\"200\"} 3\nx_total{direction=\"outbound\",status=\"200\"} 4\nx_total{direction=\"outbound\",status=\"503\"} 1\nx_total_other{a=\"ok\"} 9\n";
        assert_eq!(metric_sum(t, "x_total", &["status=\"200\""]), 7);
        assert_eq!(metric_sum(t, "x_total", &["direction=\"outbound\""]), 5);
    }

    #[test]
    fn a_small_http_run_is_correct() {
        let r = http_run(3, 10).unwrap();
        assert!(r.is_correct(), "{r:?}");
        assert_eq!(r.paths.len(), 3);
    }
}
