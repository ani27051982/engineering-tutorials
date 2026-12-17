//! The second half of `make load-test`: a short real HTTP run against the
//! gateway on `127.0.0.1:0`.
//!
//! `clients` threads each send `per_client` calls (alternating dependencies
//! `a` and `b`, one tenant per client) and measure each request's latency.
//! Timings depend on the machine, so only correctness is checked: no
//! transport errors or unexpected statuses, every request answered `200`,
//! `503` or `429`, and `/metrics` counting exactly what the clients saw.
//!
//! Author: Animesh Kumar Dubey

use crate::http::{send, Server};
use crate::metrics::Histogram;
use crate::server::{Gateway, GatewayConfig};
use std::sync::Arc;
use std::thread;
use std::time::Instant;

/// What the HTTP run measured.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HttpRun {
    /// Requests sent.
    pub requests: u64,
    /// `200` answers.
    pub ok: u64,
    /// `503` answers (a pool was full).
    pub rejected: u64,
    /// `429` answers (a tenant cap).
    pub tenant_capped: u64,
    /// Transport errors and any other status.
    pub errors: u64,
    /// Wall-clock time of the run.
    pub elapsed_ms: u64,
    /// Requests per second.
    pub req_per_s: u64,
    /// Client-side latency, microseconds.
    pub p50_us: u64,
    /// 95th percentile.
    pub p95_us: u64,
    /// 99th percentile.
    pub p99_us: u64,
    /// `bulkhead_calls_total{outcome="ok"}` summed over pools, after the run.
    pub metrics_ok: u64,
    /// `bulkhead_calls_total{outcome="rejected"}` summed over pools.
    pub metrics_rejected: u64,
    /// Largest `bulkhead_pool_in_flight` after the run (must be 0).
    pub in_flight_after: u64,
}

impl HttpRun {
    /// No errors, every request answered, and the metrics agree.
    pub fn is_correct(&self) -> bool {
        self.errors == 0
            && self.ok + self.rejected + self.tenant_capped == self.requests
            && self.metrics_ok == self.ok
            && self.metrics_rejected == self.rejected + self.tenant_capped
            && self.in_flight_after == 0
    }
}

/// Sum the samples of one metric whose label set contains `filter`.
pub fn metric_sum(text: &str, name: &str, filter: &str) -> u64 {
    text.lines()
        .filter(|l| l.starts_with(name) && l[name.len()..].starts_with('{') && l.contains(filter))
        .filter_map(|l| l.rsplit(' ').next()?.parse::<f64>().ok())
        .sum::<f64>() as u64
}

/// The most of one gauge over its label sets.
pub fn metric_max(text: &str, name: &str) -> u64 {
    text.lines()
        .filter(|l| l.starts_with(name) && l[name.len()..].starts_with('{'))
        .filter_map(|l| l.rsplit(' ').next()?.parse::<f64>().ok())
        .fold(0.0, f64::max) as u64
}

/// Run `clients` x `per_client` calls against a fresh gateway whose
/// dependencies answer at once.
pub fn http_run(clients: usize, per_client: usize) -> std::io::Result<HttpRun> {
    let mut cfg = GatewayConfig::default();
    for d in &mut cfg.deps {
        d.latency_ms = 0;
    }
    let gw = Arc::new(Gateway::new(cfg));
    let server = Server::start("127.0.0.1:0", gw.clone().handler())?;
    let addr = server.local_addr();
    let hist = Arc::new(Histogram::fine_us());
    let started = Instant::now();
    let handles: Vec<_> = (0..clients)
        .map(|c| {
            let hist = hist.clone();
            thread::spawn(move || {
                let mut counts = [0u64; 4]; // ok, 503, 429, errors
                for i in 0..per_client {
                    let dep = if i % 2 == 0 { "a" } else { "b" };
                    let t0 = Instant::now();
                    let r = send(
                        addr,
                        "GET",
                        &format!("/call/{dep}?tenant=client-{c}"),
                        &[],
                        "",
                    );
                    hist.observe(t0.elapsed().as_micros() as u64);
                    match r.map(|(s, _, _)| s) {
                        Ok(200) => counts[0] += 1,
                        Ok(503) => counts[1] += 1,
                        Ok(429) => counts[2] += 1,
                        _ => counts[3] += 1,
                    }
                }
                counts
            })
        })
        .collect();
    let mut totals = [0u64; 4];
    for h in handles {
        let c = h
            .join()
            .map_err(|_| std::io::Error::other("client panicked"))?;
        for i in 0..4 {
            totals[i] += c[i];
        }
    }
    let elapsed = started.elapsed();
    let (_, _, text) = send(addr, "GET", "/metrics", &[], "")?;
    server.shutdown();
    let requests = (clients * per_client) as u64;
    let (p50, p95, p99) = hist.percentiles();
    Ok(HttpRun {
        requests,
        ok: totals[0],
        rejected: totals[1],
        tenant_capped: totals[2],
        errors: totals[3],
        elapsed_ms: elapsed.as_millis() as u64,
        req_per_s: (requests as f64 / elapsed.as_secs_f64().max(1e-9)) as u64,
        p50_us: p50,
        p95_us: p95,
        p99_us: p99,
        metrics_ok: metric_sum(&text, "bulkhead_calls_total", "outcome=\"ok\""),
        metrics_rejected: metric_sum(&text, "bulkhead_calls_total", "outcome=\"rejected\""),
        in_flight_after: metric_max(&text, "bulkhead_pool_in_flight"),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn metric_helpers_parse_prometheus_text() {
        let t = "x_total{pool=\"a\",outcome=\"ok\"} 3\nx_total{pool=\"b\",outcome=\"ok\"} 4\nx_total{pool=\"b\",outcome=\"rejected\"} 1\nx_total_other{a=\"ok\"} 9\n";
        assert_eq!(metric_sum(t, "x_total", "outcome=\"ok\""), 7);
        assert_eq!(metric_max(t, "x_total"), 4);
    }

    #[test]
    fn a_small_http_run_is_correct() {
        let r = http_run(4, 25).unwrap();
        assert!(r.is_correct(), "{r:?}");
        assert_eq!(r.requests, 100);
    }
}
