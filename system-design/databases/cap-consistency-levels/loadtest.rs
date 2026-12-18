//! The second half of `make load-test`: a short real HTTP run against the
//! key-value service on `127.0.0.1:0`.
//!
//! Phase 1 (concurrent): `clients` threads each send `per_client` requests.
//! Each client owns 20 keys; it writes them at a rotating consistency level
//! (ONE, LOCAL_QUORUM, QUORUM, ALL) from a rotating region, and reads them
//! back at level ONE with its session token, so every read must return
//! exactly the value it last wrote (read your writes through the token).
//! One request in five reads or writes a shared key at QUORUM.
//!
//! Phase 2 (a partition): split the regions, let the failure detector
//! notice, then check that eu-west's QUORUM writes are refused (503) while
//! its ONE writes are accepted; heal, run the virtual clock for 10 s and
//! check that every replica of every key has converged (`kv_divergent_keys`
//! is 0) and an ALL read returns each eu-west write.
//!
//! Timings depend on the machine, so only correctness is checked, including
//! that `/metrics` counted exactly the requests the clients sent.
//!
//! Author: Animesh Kumar Dubey

use crate::http::{send, Server};
use crate::metrics::Histogram;
use crate::server::KvService;
use std::net::SocketAddr;
use std::sync::Arc;
use std::thread;
use std::time::Instant;

/// What the HTTP run measured.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HttpRun {
    /// Requests sent in phase 1.
    pub requests: u64,
    /// Reads among them.
    pub reads: u64,
    /// Writes among them.
    pub writes: u64,
    /// `200` answers.
    pub ok: u64,
    /// `404` answers (shared keys not written yet).
    pub not_found: u64,
    /// Transport errors and any other status.
    pub errors: u64,
    /// Own-key reads that did not return the client's last write.
    pub ryw_violations: u64,
    /// Wall-clock time of phase 1.
    pub elapsed_ms: u64,
    /// Requests per second in phase 1.
    pub req_per_s: u64,
    /// Client-side latency, microseconds.
    pub p50_us: u64,
    /// 95th percentile.
    pub p95_us: u64,
    /// 99th percentile.
    pub p99_us: u64,
    /// Simulated QUORUM latency p50 and p99 (from the service), microseconds.
    pub sim_quorum_p50_p99_us: (u64, u64),
    /// `kv_requests_total` summed after phase 1.
    pub metrics_requests: u64,
    /// `kv_requests_total{outcome="ok"}` after phase 1.
    pub metrics_ok: u64,
    /// Phase 2: eu-west QUORUM writes refused with 503 (of 10).
    pub partition_refused: u64,
    /// Phase 2: eu-west ONE writes accepted (of 10).
    pub partition_accepted: u64,
    /// Phase 2: those writes read back at ALL after healing (of 10).
    pub partition_read_back: u64,
    /// `kv_divergent_keys` after healing and 10 s of virtual time.
    pub divergent_after_heal: u64,
}

impl HttpRun {
    /// Everything answered as expected and the metrics agree.
    pub fn is_correct(&self) -> bool {
        self.errors == 0
            && self.ryw_violations == 0
            && self.ok + self.not_found == self.requests
            && self.reads + self.writes == self.requests
            && self.metrics_requests == self.requests
            && self.metrics_ok + self.not_found == self.requests
            && self.partition_refused == 10
            && self.partition_accepted == 10
            && self.partition_read_back == 10
            && self.divergent_after_heal == 0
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

/// The `"value"` field of a JSON answer (values here are plain ASCII).
pub fn json_value(body: &str) -> Option<&str> {
    let start = body.find("\"value\":\"")? + 9;
    let len = body[start..].find('"')?;
    Some(&body[start..start + len])
}

fn header<'a>(h: &'a [(String, String)], name: &str) -> Option<&'a str> {
    h.iter().find(|(k, _)| k == name).map(|(_, v)| v.as_str())
}

const LEVELS: [&str; 4] = ["one", "local_quorum", "quorum", "all"];
const REGIONS: [&str; 2] = ["us-east", "eu-west"];

fn client(addr: SocketAddr, c: usize, per_client: usize, hist: &Histogram) -> [u64; 6] {
    // ok, 404, errors, reads, writes, ryw violations
    let mut counts = [0u64; 6];
    let mut token = String::new();
    let mut last: Vec<Option<String>> = vec![None; 20];
    for i in 0..per_client {
        let region = REGIONS[(c + i / 7) % 2];
        let own = i % 20;
        let t0 = Instant::now();
        let (write, own_read, path, body) = if i % 5 == 4 {
            let key = format!("shared-{}", (c * 7 + i) % 10);
            if i % 10 == 4 {
                (
                    true,
                    false,
                    format!("/kv/{key}?cl=quorum&region={region}"),
                    format!("c{c}-{i}"),
                )
            } else {
                (
                    false,
                    false,
                    format!("/kv/{key}?cl=quorum&region={region}"),
                    String::new(),
                )
            }
        } else if last[own].is_none() || i % 3 == 0 {
            let cl = LEVELS[i % 4];
            (
                true,
                false,
                format!("/kv/c{c}-k{own}?cl={cl}&region={region}"),
                format!("c{c}-v{i}"),
            )
        } else {
            (
                false,
                true,
                format!("/kv/c{c}-k{own}?cl=one&region={region}"),
                String::new(),
            )
        };
        let headers: Vec<(&str, &str)> = if token.is_empty() {
            vec![]
        } else {
            vec![("X-Session-Token", token.as_str())]
        };
        let r = send(
            addr,
            if write { "PUT" } else { "GET" },
            &path,
            &headers,
            &body,
        );
        hist.observe(t0.elapsed().as_micros() as u64);
        counts[if write { 4 } else { 3 }] += 1;
        match r {
            Ok((200, h, b)) => {
                counts[0] += 1;
                if let Some(t) = header(&h, "x-session-token") {
                    token = t.to_string();
                }
                if write && !path.starts_with("/kv/shared-") {
                    // An own-key write: remember it.
                    last[own] = Some(body.clone());
                }
                if own_read && json_value(&b) != last[own].as_deref() {
                    counts[5] += 1;
                }
            }
            Ok((404, _, _)) if !own_read && !write => counts[1] += 1,
            _ => counts[2] += 1,
        }
    }
    counts
}

/// Run phase 1 with `clients` x `per_client` requests, then phase 2.
pub fn http_run(clients: usize, per_client: usize) -> std::io::Result<HttpRun> {
    let svc = Arc::new(KvService::default_service());
    let server = Server::start("127.0.0.1:0", svc.clone().handler())?;
    let addr = server.local_addr();
    let hist = Arc::new(Histogram::fine_us());
    let started = Instant::now();
    let handles: Vec<_> = (0..clients)
        .map(|c| {
            let hist = hist.clone();
            thread::spawn(move || client(addr, c, per_client, &hist))
        })
        .collect();
    let mut t = [0u64; 6];
    for h in handles {
        let c = h
            .join()
            .map_err(|_| std::io::Error::other("client panicked"))?;
        for i in 0..6 {
            t[i] += c[i];
        }
    }
    let elapsed = started.elapsed();
    let (_, _, text) = send(addr, "GET", "/metrics", &[], "")?;
    let quorum = &svc.metrics().latency_by_cl[2];
    let (q50, _, q99) = quorum.percentiles();

    // Phase 2: a partition between the regions.
    send(addr, "POST", "/admin/partition", &[], "")?;
    send(addr, "POST", "/admin/clock/advance?ms=2000", &[], "")?;
    let (mut refused, mut accepted, mut read_back) = (0, 0, 0);
    for i in 0..10 {
        let (s, _, _) = send(
            addr,
            "PUT",
            &format!("/kv/p-{i}?cl=quorum&region=eu-west"),
            &[],
            "refused",
        )?;
        refused += u64::from(s == 503);
        let (s, _, _) = send(
            addr,
            "PUT",
            &format!("/kv/p-{i}?cl=one&region=eu-west"),
            &[],
            &format!("eu-{i}"),
        )?;
        accepted += u64::from(s == 200);
    }
    send(addr, "POST", "/admin/heal", &[], "")?;
    send(addr, "POST", "/admin/clock/advance?ms=10000", &[], "")?;
    let (_, _, after) = send(addr, "GET", "/metrics", &[], "")?;
    for i in 0..10 {
        let (s, _, b) = send(addr, "GET", &format!("/kv/p-{i}?cl=all"), &[], "")?;
        read_back += u64::from(s == 200 && json_value(&b) == Some(format!("eu-{i}").as_str()));
    }
    server.shutdown();
    let requests = (clients * per_client) as u64;
    let (p50, p95, p99) = hist.percentiles();
    Ok(HttpRun {
        requests,
        reads: t[3],
        writes: t[4],
        ok: t[0],
        not_found: t[1],
        errors: t[2],
        ryw_violations: t[5],
        elapsed_ms: elapsed.as_millis() as u64,
        req_per_s: (requests as f64 / elapsed.as_secs_f64().max(1e-9)) as u64,
        p50_us: p50,
        p95_us: p95,
        p99_us: p99,
        sim_quorum_p50_p99_us: (q50, q99),
        metrics_requests: metric_sum(&text, "kv_requests_total", ""),
        metrics_ok: metric_sum(&text, "kv_requests_total", "outcome=\"ok\""),
        partition_refused: refused,
        partition_accepted: accepted,
        partition_read_back: read_back,
        divergent_after_heal: metric_value(&after, "kv_divergent_keys"),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn metric_helpers_parse_prometheus_text() {
        let t = "x_total{a=\"1\"} 3\nx_total{a=\"2\"} 4\ny 9\ny_other 1\n";
        assert_eq!(metric_sum(t, "x_total", "a=\"1\""), 3);
        assert_eq!(metric_sum(t, "x_total", ""), 7);
        assert_eq!(metric_value(t, "y"), 9);
        assert_eq!(metric_value(t, "z"), 0);
        assert_eq!(json_value("{\"key\":\"k\",\"value\":\"v1\"}"), Some("v1"));
        assert_eq!(json_value("{}"), None);
    }

    #[test]
    fn a_small_http_run_is_correct() {
        let r = http_run(3, 60).unwrap();
        assert!(r.is_correct(), "{r:?}");
        assert_eq!(r.requests, 180);
        assert!(r.writes > 0 && r.reads > 0);
    }
}
