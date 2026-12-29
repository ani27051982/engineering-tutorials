//! The load test.
//!
//! **Part 1, deterministic** ([`day_table`]): the same seeded working day
//! (about 17,500 trips in a 3,120-person tower) through every dispatch
//! configuration on the virtual clock. Its numbers are in
//! `tests/regression/golden/loadtest.json` and a regression test checks
//! them.
//!
//! **Part 2, real HTTP** ([`http_run`]): the service on `127.0.0.1:0`
//! with its clock running fast, several client threads sending
//! destination requests (some retried with the same `Idempotency-Key`,
//! as a kiosk does after a timeout), and an operator who crashes the
//! primary controller and breaks a car down mid-run. It then waits until
//! everyone has arrived and checks over HTTP that every request was
//! served exactly once, that retries got the same request back, that no
//! safety invariant broke and that `/metrics` agrees. Timings depend on
//! the machine; the checks do not.
//!
//! Author: Animesh Kumar Dubey

use crate::http::{send, Server};
use crate::rng::{round_to, SplitMix64};
use crate::server::{Service, ServiceConfig};
use crate::study::day_runs;
use std::collections::BTreeMap;
use std::net::SocketAddr;
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

/// One row of the day table.
#[derive(Debug, Clone, PartialEq)]
pub struct DayRow {
    /// Configuration.
    pub config: &'static str,
    /// Trips.
    pub passengers: u64,
    /// Delivered exactly once.
    pub delivered: u64,
    /// Average wait, s.
    pub wait_avg_s: f64,
    /// p95 wait, s.
    pub wait_p95_s: f64,
    /// p99 wait, s.
    pub wait_p99_s: f64,
    /// Waits over 60 s, % of passengers.
    pub long_wait_pct: f64,
    /// Average journey (hall to floor), s.
    pub journey_avg_s: f64,
    /// Best 5 minutes, people.
    pub hc5_peak: u32,
    /// Net energy with regenerative drives, kWh.
    pub kwh_regen: f64,
    /// Energy with resistor braking, kWh.
    pub kwh_no_regen: f64,
    /// Safety violations.
    pub violations: u64,
    /// Morning peak hour (08:00 to 09:00) p95 wait, s.
    pub morning_p95_s: f64,
}

/// Part 1: the whole day for every configuration.
pub fn day_table() -> Vec<DayRow> {
    day_runs()
        .iter()
        .map(|d| {
            let r = &d.report;
            DayRow {
                config: d.config.name(),
                passengers: r.passengers,
                delivered: r.delivered,
                wait_avg_s: r.wait_avg_s,
                wait_p95_s: r.wait_p95_s,
                wait_p99_s: r.wait_p99_s,
                long_wait_pct: r.long_wait_pct,
                journey_avg_s: r.journey_avg_s,
                hc5_peak: r.hc5_peak,
                kwh_regen: r.total_kwh_regen,
                kwh_no_regen: r.total_kwh_no_regen,
                violations: r.violations,
                morning_p95_s: d.by_hour[8].3,
            }
        })
        .collect()
}

/// Settings of the real HTTP run.
#[derive(Debug, Clone)]
pub struct HttpRunConfig {
    /// Client threads.
    pub clients: u32,
    /// Destination requests per client.
    pub requests_per_client: u32,
    /// Share of requests sent a second time with the same key.
    pub retry_share: f64,
    /// Virtual seconds per real second.
    pub speed: f64,
    /// Real milliseconds between one client's requests.
    pub gap_ms: u64,
    /// Crash the primary controller after this many requests in total.
    pub crash_after: u32,
    /// Break car C down after this many requests in total.
    pub breakdown_after: u32,
    /// Give up after this long, real seconds.
    pub timeout_s: u64,
    /// Seed of the clients' trips.
    pub seed: u64,
}

impl Default for HttpRunConfig {
    fn default() -> Self {
        HttpRunConfig {
            clients: 8,
            requests_per_client: 40,
            retry_share: 0.1,
            speed: 40.0,
            gap_ms: 8,
            crash_after: 100,
            breakdown_after: 160,
            timeout_s: 45,
            seed: 2024,
        }
    }
}

/// What the HTTP run measured and checked.
#[derive(Debug, Clone, PartialEq)]
pub struct HttpRunReport {
    /// Distinct destination requests.
    pub requests: u64,
    /// Retries (same key) that came back with the same request id.
    pub retries_matched: u64,
    /// HTTP calls made by the clients (requests, retries, polls).
    pub http_calls: u64,
    /// Client-side latency of all calls, ms: p50, p95, p99.
    pub latency_ms: (f64, f64, f64),
    /// The same calls per real second (over the time they took, the status
    /// reads after everyone had arrived included).
    pub calls_per_s: f64,
    /// Real seconds until everyone had arrived.
    pub real_s: f64,
    /// Virtual seconds the run covered.
    pub virtual_s: f64,
    /// Wait of the passengers, virtual s: p50, p95, p99 (from the
    /// service's histogram).
    pub wait_s: (f64, f64, f64),
    /// Controller that held the lease at the end and its token.
    pub leader_at_end: String,
    /// Failovers counted by the service.
    pub failovers: u64,
}

fn call(
    addr: SocketAddr,
    method: &str,
    target: &str,
    headers: &[(&str, &str)],
    body: &str,
) -> Result<(u16, String), String> {
    send(addr, method, target, headers, body)
        .map(|(s, _, b)| (s, b))
        .map_err(|e| format!("{method} {target}: {e}"))
}

fn field<'a>(json: &'a str, key: &str) -> Option<&'a str> {
    let pat = format!("\"{key}\":");
    let start = json.find(&pat)? + pat.len();
    let rest = &json[start..];
    let end = rest.find([',', '}']).unwrap_or(rest.len());
    Some(rest[..end].trim_matches('"'))
}

fn metric(text: &str, line_start: &str) -> Option<f64> {
    text.lines()
        .find(|l| l.starts_with(line_start))
        .and_then(|l| l.rsplit(' ').next())
        .and_then(|v| v.parse().ok())
}

fn pct(sorted: &[f64], q: f64) -> f64 {
    if sorted.is_empty() {
        return 0.0;
    }
    let k = ((q * sorted.len() as f64).ceil() as usize).clamp(1, sorted.len()) - 1;
    round_to(sorted[k], 2)
}

/// Part 2: the real HTTP run. Returns the report, or what went wrong.
pub fn http_run(cfg: &HttpRunConfig) -> Result<HttpRunReport, String> {
    let svc = Arc::new(Service::new(ServiceConfig {
        speed: cfg.speed,
        ..ServiceConfig::default()
    }));
    let clock = svc.spawn_clock();
    let server = Server::start_with("127.0.0.1:0", svc.clone().handler(), svc.clone().refuser())
        .map_err(|e| e.to_string())?;
    let addr = server.local_addr();
    let result = drive(cfg, addr, &svc);
    svc.stop();
    let _ = clock.join();
    server.shutdown();
    result
}

struct Shared {
    sent: u32,
    latencies_ms: Vec<f64>,
    ids: BTreeMap<String, String>, // key -> id
    retries_matched: u64,
    errors: Vec<String>,
}

fn drive(
    cfg: &HttpRunConfig,
    addr: SocketAddr,
    svc: &Arc<Service>,
) -> Result<HttpRunReport, String> {
    let t0 = Instant::now();
    let shared = Arc::new(Mutex::new(Shared {
        sent: 0,
        latencies_ms: Vec::new(),
        ids: BTreeMap::new(),
        retries_matched: 0,
        errors: Vec::new(),
    }));
    let lock = |s: &Arc<Mutex<Shared>>| s.lock().unwrap_or_else(|p| p.into_inner()).sent;
    // The operator: crash the primary, break a car, repair it, restart.
    let op_shared = shared.clone();
    let (crash_after, breakdown_after, timeout) =
        (cfg.crash_after, cfg.breakdown_after, cfg.timeout_s);
    let operator = thread::spawn(move || -> Result<(), String> {
        let deadline = Instant::now() + Duration::from_secs(timeout);
        let wait_for = |n: u32| {
            while lock(&op_shared) < n && Instant::now() < deadline {
                thread::sleep(Duration::from_millis(2));
            }
        };
        wait_for(crash_after);
        let (s, b) = call(addr, "POST", "/v1/admin/controllers/ctl-a/crash", &[], "")?;
        if s != 200 {
            return Err(format!("crash ctl-a: {s} {b}"));
        }
        wait_for(breakdown_after);
        let (s, b) = call(addr, "POST", "/v1/admin/cars/C/breakdown", &[], "")?;
        if s != 200 {
            return Err(format!("breakdown C: {s} {b}"));
        }
        // The rescue brings it to a floor and lets people out; then repair.
        loop {
            let (s, _) = call(addr, "POST", "/v1/admin/cars/C/repair", &[], "")?;
            if s == 200 {
                break;
            }
            if Instant::now() > deadline {
                return Err("car C never became repairable".into());
            }
            thread::sleep(Duration::from_millis(20));
        }
        let (s, b) = call(addr, "POST", "/v1/admin/controllers/ctl-a/restart", &[], "")?;
        if s != 200 {
            return Err(format!("restart ctl-a: {s} {b}"));
        }
        Ok(())
    });
    let mut clients = Vec::new();
    for c in 0..cfg.clients {
        let shared = shared.clone();
        let cfg = cfg.clone();
        clients.push(thread::spawn(move || {
            let mut rng = SplitMix64::new(cfg.seed ^ ((c as u64 + 1) << 20));
            let mut lat = Vec::new();
            let mut errors = Vec::new();
            for n in 0..cfg.requests_per_client {
                // Lobby to a random floor, or a floor to the lobby, or between floors.
                let r = rng.next_f64();
                let (from, to) = if r < 0.5 {
                    (0, 1 + rng.below(39))
                } else if r < 0.8 {
                    (1 + rng.below(39), 0)
                } else {
                    let a = 1 + rng.below(39);
                    (a, 1 + (a + rng.below(38)) % 39)
                };
                let key = format!("client{c}-{n}");
                let body = format!("{{\"from\":{from},\"to\":{to}}}");
                let rid = format!("lt-{c}-{n}");
                let headers = [
                    ("Idempotency-Key", key.as_str()),
                    ("X-Request-Id", rid.as_str()),
                ];
                let t = Instant::now();
                let first = call(addr, "POST", "/v1/destination-requests", &headers, &body);
                lat.push(t.elapsed().as_secs_f64() * 1000.0);
                let id = match first {
                    Ok((202, b)) => field(&b, "id").map(str::to_string),
                    Ok((s, b)) => {
                        errors.push(format!("{key}: {s} {b}"));
                        None
                    }
                    Err(e) => {
                        errors.push(e);
                        None
                    }
                };
                let mut matched = 0;
                if let Some(id) = &id {
                    if rng.chance(cfg.retry_share) {
                        let t = Instant::now();
                        match call(addr, "POST", "/v1/destination-requests", &headers, &body) {
                            Ok((200, b)) if field(&b, "id") == Some(id.as_str()) => matched = 1,
                            Ok((s, b)) => errors.push(format!("retry {key}: {s} {b}")),
                            Err(e) => errors.push(e),
                        }
                        lat.push(t.elapsed().as_secs_f64() * 1000.0);
                    }
                }
                {
                    let mut s = shared.lock().unwrap_or_else(|p| p.into_inner());
                    s.sent += 1;
                    s.retries_matched += matched;
                    if let Some(id) = id {
                        if s.ids.insert(key, id).is_some() {
                            errors.push("a key was used twice by the clients".into());
                        }
                    }
                }
                thread::sleep(Duration::from_millis(cfg.gap_ms));
            }
            let mut s = shared.lock().unwrap_or_else(|p| p.into_inner());
            s.latencies_ms.extend(lat);
            s.errors.extend(errors);
        }));
    }
    for c in clients {
        c.join()
            .map_err(|_| "a client thread panicked".to_string())?;
    }
    operator
        .join()
        .map_err(|_| "the operator thread panicked".to_string())??;
    // Wait until everyone has arrived.
    let deadline = t0 + Duration::from_secs(cfg.timeout_s);
    let status = loop {
        let (_, b) = call(addr, "GET", "/v1/status", &[], "")?;
        if field(&b, "pending") == Some("0") {
            break b;
        }
        if Instant::now() > deadline {
            return Err(format!(
                "not everyone arrived within {} s: {}",
                cfg.timeout_s,
                &b[..b.len().min(300)]
            ));
        }
        thread::sleep(Duration::from_millis(20));
    };
    let real_s = t0.elapsed().as_secs_f64();
    let mut s = std::mem::replace(
        &mut *shared.lock().unwrap_or_else(|p| p.into_inner()),
        Shared {
            sent: 0,
            latencies_ms: Vec::new(),
            ids: BTreeMap::new(),
            retries_matched: 0,
            errors: Vec::new(),
        },
    );
    if !s.errors.is_empty() {
        return Err(format!(
            "{} client errors, first: {}",
            s.errors.len(),
            s.errors[0]
        ));
    }
    // Every request exactly once: distinct ids, each delivered.
    let expected = (cfg.clients * cfg.requests_per_client) as usize;
    let mut ids: Vec<&String> = s.ids.values().collect();
    ids.sort();
    ids.dedup();
    if s.ids.len() != expected || ids.len() != expected {
        return Err(format!(
            "{} keys and {} distinct ids for {expected} requests",
            s.ids.len(),
            ids.len()
        ));
    }
    for id in &ids {
        let t = Instant::now();
        let (code, b) = call(
            addr,
            "GET",
            &format!("/v1/destination-requests/{id}"),
            &[],
            "",
        )?;
        s.latencies_ms.push(t.elapsed().as_secs_f64() * 1000.0);
        if code != 200 || field(&b, "status") != Some("delivered") {
            return Err(format!("{id} not delivered: {code} {b}"));
        }
    }
    let timed_s = t0.elapsed().as_secs_f64();
    for (k, want) in [
        ("duplicate_deliveries", "0"),
        ("invariant_violations", "0"),
        ("mode", "normal"),
    ] {
        if field(&status, k) != Some(want) {
            return Err(format!(
                "status {k} is {:?}, want {want}",
                field(&status, k)
            ));
        }
    }
    let (_, metrics) = call(addr, "GET", "/metrics", &[], "")?;
    let delivered = metric(&metrics, "elevator_passengers_delivered_total ").unwrap_or(-1.0);
    let dup = metric(
        &metrics,
        "elevator_destination_requests_total{result=\"duplicate\"} ",
    )
    .unwrap_or(0.0);
    let failovers = metric(&metrics, "elevator_controller_failovers_total ").unwrap_or(0.0) as u64;
    if delivered != expected as f64 {
        return Err(format!(
            "/metrics counts {delivered} deliveries, want {expected}"
        ));
    }
    if dup != s.retries_matched as f64 {
        return Err(format!(
            "/metrics counts {dup} duplicates, clients matched {}",
            s.retries_matched
        ));
    }
    if failovers < 1 || field(&status, "leader") != Some("ctl-b") {
        return Err(format!(
            "expected ctl-b to lead after the crash: {}",
            &status[..status.len().min(300)]
        ));
    }
    let virtual_s = field(&status, "virtual_time_s")
        .and_then(|v| v.parse().ok())
        .unwrap_or(0.0);
    let m = svc.metrics();
    let q = |x: f64| round_to(m.wait_ms.quantile(x) / 1000.0, 1);
    s.latencies_ms.sort_by(f64::total_cmp);
    let calls = s.latencies_ms.len() as u64;
    Ok(HttpRunReport {
        requests: expected as u64,
        retries_matched: s.retries_matched,
        http_calls: calls,
        latency_ms: (
            pct(&s.latencies_ms, 0.5),
            pct(&s.latencies_ms, 0.95),
            pct(&s.latencies_ms, 0.99),
        ),
        calls_per_s: round_to(calls as f64 / timed_s, 0),
        real_s: round_to(real_s, 2),
        virtual_s,
        wait_s: (q(0.5), q(0.95), q(0.99)),
        leader_at_end: format!(
            "{} (token {})",
            field(&status, "leader").unwrap_or("?"),
            field(&status, "fencing_token").unwrap_or("?")
        ),
        failovers,
    })
}
