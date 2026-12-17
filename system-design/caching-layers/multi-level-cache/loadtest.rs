//! The second half of `make load-test`: a short real HTTP run against the
//! cache service on `127.0.0.1:0`.
//!
//! `clients` threads each send `per_client` requests: mostly reads of a
//! small hot set of items (so the near caches fill and answer), some reads
//! of missing items (404, negative-cached) and one write in 20, each on a
//! rotating application instance. Timings depend on the machine, so only
//! correctness is checked: no transport errors or unexpected statuses, and
//! `/metrics` counting exactly what the clients sent (reads by level add up
//! to the reads, writes to the writes, every published invalidation
//! delivered to every other instance).
//!
//! Author: Animesh Kumar Dubey

use crate::http::{send, Server};
use crate::metrics::Histogram;
use crate::server::{default_fleet, CacheService};
use std::sync::Arc;
use std::thread;
use std::time::Instant;

/// What the HTTP run measured.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HttpRun {
    /// Requests sent.
    pub requests: u64,
    /// Reads sent.
    pub reads: u64,
    /// Writes sent.
    pub writes: u64,
    /// `200` answers to reads.
    pub ok: u64,
    /// `404` answers (missing items).
    pub not_found: u64,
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
    /// `mlc_reads_total` by source after the run: l1, l2, db.
    pub metrics_reads: [u64; 3],
    /// `mlc_coalesced_reads_total`.
    pub metrics_coalesced: u64,
    /// `mlc_db_writes_total`.
    pub metrics_writes: u64,
    /// `mlc_invalidations_total{event="delivered"}`.
    pub metrics_delivered: u64,
    /// Application instances of the service.
    pub instances: u64,
}

impl HttpRun {
    /// Share of reads answered by L1, percent.
    pub fn l1_pct(&self) -> f64 {
        100.0 * self.metrics_reads[0] as f64 / self.reads.max(1) as f64
    }

    /// No errors, every request answered, and the metrics agree.
    pub fn is_correct(&self) -> bool {
        self.errors == 0
            && self.ok + self.not_found == self.reads
            && self.reads + self.writes == self.requests
            && self.metrics_reads.iter().sum::<u64>() == self.reads
            && self.metrics_writes == self.writes
            && self.metrics_delivered == self.writes * (self.instances - 1)
    }
}

/// The value of one un-labelled sample.
pub fn metric_value(text: &str, name: &str) -> u64 {
    text.lines()
        .find(|l| l.split_whitespace().next() == Some(name))
        .and_then(|l| l.rsplit(' ').next()?.parse::<f64>().ok())
        .unwrap_or(0.0) as u64
}

/// Sum the samples of one metric whose label set contains `filter`.
pub fn metric_sum(text: &str, name: &str, filter: &str) -> u64 {
    text.lines()
        .filter(|l| l.starts_with(name) && l[name.len()..].starts_with('{') && l.contains(filter))
        .filter_map(|l| l.rsplit(' ').next()?.parse::<f64>().ok())
        .sum::<f64>() as u64
}

/// Run `clients` x `per_client` requests against a fresh service whose
/// database answers at once.
pub fn http_run(clients: usize, per_client: usize) -> std::io::Result<HttpRun> {
    let svc = Arc::new(CacheService::new(default_fleet()));
    let instances = svc.fleet().instances();
    let server = Server::start("127.0.0.1:0", svc.clone().handler())?;
    let addr = server.local_addr();
    let hist = Arc::new(Histogram::fine_us());
    let started = Instant::now();
    let handles: Vec<_> = (0..clients)
        .map(|c| {
            let hist = hist.clone();
            thread::spawn(move || {
                // ok, 404, errors, reads, writes
                let mut counts = [0u64; 5];
                for i in 0..per_client {
                    let n = c * per_client + i;
                    let inst = n % instances;
                    let t0 = Instant::now();
                    let (r, write) = if n % 20 == 0 {
                        let id = 1 + (n / 20) % 50;
                        let path = format!("/items/{id}?instance={inst}");
                        (send(addr, "PUT", &path, &[], &format!("v-{n}")), true)
                    } else if n % 20 == 7 {
                        let path = format!("/items/{}?instance={inst}", 5_000_000 + n % 10);
                        (send(addr, "GET", &path, &[], ""), false)
                    } else {
                        let id = 1 + (n * 7) % 200;
                        let path = format!("/items/{id}?instance={inst}");
                        (send(addr, "GET", &path, &[], ""), false)
                    };
                    hist.observe(t0.elapsed().as_micros() as u64);
                    counts[if write { 4 } else { 3 }] += 1;
                    match (r.map(|(s, _, _)| s), write) {
                        (Ok(200), true) => {}
                        (Ok(200), false) => counts[0] += 1,
                        (Ok(404), false) => counts[1] += 1,
                        _ => counts[2] += 1,
                    }
                }
                counts
            })
        })
        .collect();
    let mut totals = [0u64; 5];
    for h in handles {
        let c = h
            .join()
            .map_err(|_| std::io::Error::other("client panicked"))?;
        for i in 0..5 {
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
        reads: totals[3],
        writes: totals[4],
        ok: totals[0],
        not_found: totals[1],
        errors: totals[2],
        elapsed_ms: elapsed.as_millis() as u64,
        req_per_s: (requests as f64 / elapsed.as_secs_f64().max(1e-9)) as u64,
        p50_us: p50,
        p95_us: p95,
        p99_us: p99,
        metrics_reads: [
            metric_sum(&text, "mlc_reads_total", "source=\"l1\""),
            metric_sum(&text, "mlc_reads_total", "source=\"l2\""),
            metric_sum(&text, "mlc_reads_total", "source=\"db\""),
        ],
        metrics_coalesced: metric_value(&text, "mlc_coalesced_reads_total"),
        metrics_writes: metric_value(&text, "mlc_db_writes_total"),
        metrics_delivered: metric_sum(&text, "mlc_invalidations_total", "event=\"delivered\""),
        instances: instances as u64,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn metric_helpers_parse_prometheus_text() {
        let t = "x_total{source=\"l1\"} 3\nx_total{source=\"l2\"} 4\ny 9\ny_other 1\n";
        assert_eq!(metric_sum(t, "x_total", "source=\"l1\""), 3);
        assert_eq!(metric_sum(t, "x_total", ""), 7);
        assert_eq!(metric_value(t, "y"), 9);
        assert_eq!(metric_value(t, "z"), 0);
    }

    #[test]
    fn a_small_http_run_is_correct() {
        let r = http_run(4, 50).unwrap();
        assert!(r.is_correct(), "{r:?}");
        assert_eq!(r.requests, 200);
        assert!(r.writes > 0 && r.not_found > 0);
    }
}
