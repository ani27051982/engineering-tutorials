//! The second half of `make load-test`: a short real HTTP run against the
//! geo service on `127.0.0.1:0`.
//!
//! Phase 1 (concurrent): `clients` threads each send `per_client`
//! requests. Every client is a user whose requests bounce between the
//! three client locations (india, europe, us), so consecutive requests land
//! in different regions. It writes its own keys and reads them back from
//! another location with its session token, so every read must return
//! exactly the value it last wrote (read your writes across regions). One
//! request in four likes a shared post (a CRDT counter every region writes
//! to at once).
//!
//! Phase 2 (a region outage): crash us-east, write 10 keys from the us
//! (the clients fail over to eu-west after a connect timeout), recover it,
//! run the virtual clock 10 s, then check that us clients are served by
//! us-east again (failback), the 10 writes are readable there, every
//! region holds the same data and the like counter equals the number of
//! acknowledged likes from every location.
//!
//! Timings depend on the machine, so only correctness is checked,
//! including that `/metrics` counted exactly the requests the clients sent.
//!
//! Author: Animesh Kumar Dubey

use crate::http::{send, Server};
use crate::metrics::Histogram;
use crate::net::LOCATIONS;
use crate::server::GeoService;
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
    /// Writes among them (likes included).
    pub writes: u64,
    /// Likes acknowledged.
    pub likes: u64,
    /// `200` answers.
    pub ok: u64,
    /// Transport errors and any other status.
    pub errors: u64,
    /// Own-key reads that did not return the client's last write.
    pub ryw_violations: u64,
    /// Reads that waited for replication to catch up with the session
    /// token (the previous write landed in another region).
    pub session_waits: u64,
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
    /// Simulated latency p50 and p99 of local answers, microseconds.
    pub sim_local_p50_p99_us: (u64, u64),
    /// `geo_requests_total` summed after phase 1.
    pub metrics_requests: u64,
    /// `geo_requests_total{outcome="ok"}` after phase 1.
    pub metrics_ok: u64,
    /// Phase 2: us writes accepted while us-east was down (of 10).
    pub outage_accepted: u64,
    /// Phase 2: of those, served by eu-west.
    pub outage_served_by_eu_west: u64,
    /// Phase 2: after recovery, us reads served by us-east with the right
    /// value (of 10).
    pub failback_read_back: u64,
    /// Phase 2: the like counter read from each location after recovery
    /// equals `likes` (of 3).
    pub counter_exact: u64,
    /// `geo_divergent_keys` after recovery and 10 s of virtual time.
    pub divergent_after_recovery: u64,
}

impl HttpRun {
    /// Everything answered as expected and the metrics agree.
    pub fn is_correct(&self) -> bool {
        self.errors == 0
            && self.ryw_violations == 0
            && self.ok == self.requests
            && self.reads + self.writes == self.requests
            && self.metrics_requests == self.requests
            && self.metrics_ok == self.requests
            && self.outage_accepted == 10
            && self.outage_served_by_eu_west == 10
            && self.failback_read_back == 10
            && self.counter_exact == 3
            && self.divergent_after_recovery == 0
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

/// A string field of a JSON answer (values here are plain ASCII).
pub fn json_field<'a>(body: &'a str, name: &str) -> Option<&'a str> {
    let pat = format!("\"{name}\":\"");
    let start = body.find(&pat)? + pat.len();
    let len = body[start..].find('"')?;
    Some(&body[start..start + len])
}

fn header<'a>(h: &'a [(String, String)], name: &str) -> Option<&'a str> {
    h.iter().find(|(k, _)| k == name).map(|(_, v)| v.as_str())
}

// ok, errors, reads, writes, ryw violations, likes, session waits
fn client(addr: SocketAddr, c: usize, per_client: usize, hist: &Histogram) -> [u64; 7] {
    let mut counts = [0u64; 7];
    let mut token = String::new();
    let mut last: Vec<Option<String>> = vec![None; 8];
    for i in 0..per_client {
        // The user's requests bounce: a different location every request.
        let from = LOCATIONS[(c + i) % 3];
        let own = (i / 2) % 8;
        let like = i % 4 == 3;
        let write = !like && (last[own].is_none() || i % 2 == 0);
        let (method, path, body) = if like {
            (
                "POST",
                format!("/counters/post:hot/incr?from={from}"),
                String::new(),
            )
        } else if write {
            (
                "PUT",
                format!("/kv/user:{c}:k{own}?from={from}"),
                format!("c{c}-v{i}"),
            )
        } else {
            (
                "GET",
                format!("/kv/user:{c}:k{own}?from={from}"),
                String::new(),
            )
        };
        let headers: Vec<(&str, &str)> = if token.is_empty() {
            vec![]
        } else {
            vec![("X-Session-Token", token.as_str())]
        };
        let t0 = Instant::now();
        let r = send(addr, method, &path, &headers, &body);
        hist.observe(t0.elapsed().as_micros() as u64);
        counts[if method == "GET" { 2 } else { 3 }] += 1;
        match r {
            Ok((200, h, b)) => {
                counts[0] += 1;
                if let Some(t) = header(&h, "x-session-token") {
                    token = t.to_string();
                }
                if method == "GET" && !b.contains("\"session_wait_ms\":0.00,") {
                    counts[6] += 1;
                }
                if like {
                    counts[5] += 1;
                } else if write {
                    last[own] = Some(body.clone());
                } else if json_field(&b, "value") != last[own].as_deref() {
                    counts[4] += 1;
                }
            }
            _ => counts[1] += 1,
        }
    }
    counts
}

/// Run phase 1 with `clients` x `per_client` requests, then phase 2.
pub fn http_run(clients: usize, per_client: usize) -> std::io::Result<HttpRun> {
    let svc = Arc::new(GeoService::default_service());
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
    let mut t = [0u64; 7];
    for h in handles {
        let c = h
            .join()
            .map_err(|_| std::io::Error::other("client panicked"))?;
        for i in 0..7 {
            t[i] += c[i];
        }
    }
    let elapsed = started.elapsed();
    let (_, _, text) = send(addr, "GET", "/metrics", &[], "")?;
    let (l50, _, l99) = svc.metrics().latency[0].percentiles();

    // Phase 2: us-east goes down.
    send(addr, "POST", "/admin/crash?region=us-east", &[], "")?;
    let (mut accepted, mut by_eu) = (0, 0);
    for i in 0..10 {
        let (s, h, _) = send(
            addr,
            "PUT",
            &format!("/kv/outage:{i}?from=us"),
            &[],
            &format!("o{i}"),
        )?;
        accepted += u64::from(s == 200);
        by_eu += u64::from(s == 200 && header(&h, "x-region") == Some("eu-west"));
    }
    send(addr, "POST", "/admin/clock/advance?ms=3000", &[], "")?;
    send(addr, "POST", "/admin/recover?region=us-east", &[], "")?;
    send(addr, "POST", "/admin/clock/advance?ms=10000", &[], "")?;
    let (_, _, after) = send(addr, "GET", "/metrics", &[], "")?;
    let mut read_back = 0;
    for i in 0..10 {
        let (s, h, b) = send(addr, "GET", &format!("/kv/outage:{i}?from=us"), &[], "")?;
        read_back += u64::from(
            s == 200
                && header(&h, "x-region") == Some("us-east")
                && json_field(&b, "value") == Some(format!("o{i}").as_str()),
        );
    }
    let mut exact = 0;
    for from in LOCATIONS {
        let (s, _, b) = send(
            addr,
            "GET",
            &format!("/counters/post:hot?from={from}"),
            &[],
            "",
        )?;
        exact += u64::from(s == 200 && json_field(&b, "value") == Some(t[5].to_string().as_str()));
    }
    server.shutdown();
    let requests = (clients * per_client) as u64;
    let (p50, p95, p99) = hist.percentiles();
    Ok(HttpRun {
        requests,
        reads: t[2],
        writes: t[3],
        likes: t[5],
        ok: t[0],
        errors: t[1],
        ryw_violations: t[4],
        session_waits: t[6],
        elapsed_ms: elapsed.as_millis() as u64,
        req_per_s: (requests as f64 / elapsed.as_secs_f64().max(1e-9)) as u64,
        p50_us: p50,
        p95_us: p95,
        p99_us: p99,
        sim_local_p50_p99_us: (l50, l99),
        metrics_requests: metric_sum(&text, "geo_requests_total", ""),
        metrics_ok: metric_sum(&text, "geo_requests_total", "outcome=\"ok\""),
        outage_accepted: accepted,
        outage_served_by_eu_west: by_eu,
        failback_read_back: read_back,
        counter_exact: exact,
        divergent_after_recovery: metric_value(&after, "geo_divergent_keys"),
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
        assert_eq!(
            json_field("{\"value\":\"v1\",\"x\":1}", "value"),
            Some("v1")
        );
        assert_eq!(json_field("{}", "value"), None);
    }

    #[test]
    fn a_small_http_run_is_correct() {
        let r = http_run(3, 40).expect("run");
        assert!(r.is_correct(), "{r:?}");
        assert!(r.session_waits > 0, "{r:?}");
    }
}
