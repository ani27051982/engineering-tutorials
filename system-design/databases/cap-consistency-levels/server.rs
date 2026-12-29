//! The key-value service: the simulated 5-replica, 2-region cluster behind a
//! JSON-over-HTTP API, with the consistency level chosen per request.
//!
//! | Method and path | Answer |
//! |---|---|
//! | `GET /health` | `{"status":"ok"}` |
//! | `PUT /kv/{key}?cl=quorum&region=us-east&via=a1` (body: the value) | `200 {"key":"k","ts":"...","cl":"quorum",...}`; `503` refused (too few replicas believed up, nothing written); `504` timed out (**the write may have been applied**); `409` too many siblings (vector clocks, nothing written) |
//! | `GET /kv/{key}?cl=one` | `200 {"key":"k","value":"v","siblings":["v"],"ts":"...",...}`; `404` no value; `503`; `504` |
//! | `GET /replicas/{key}` | what every replica holds for the key, and which nodes are its home replicas |
//! | `GET /metrics` | Prometheus text: requests by operation, level and outcome, latency per level, hints, read repairs, anti-entropy, messages, node state, divergent keys |
//! | `POST /admin/partition` | split the regions (`?groups=0,0,0,1,1` for any other split) |
//! | `POST /admin/heal` | heal the partition |
//! | `POST /admin/crash?node=b1`, `POST /admin/restart?node=b1` | crash a node (it keeps its data) or bring it back |
//! | `POST /admin/clock/advance?ms=N` | run the cluster's virtual clock forward: the failure detector notices, hints are replayed, anti-entropy runs |
//! | `POST /admin/anti-entropy` | one Merkle-tree anti-entropy round between every reachable pair, then 1 s of virtual time for the repairs to land |
//!
//! `cl` is `one`, `quorum`, `all` or `local_quorum` (default `quorum`);
//! `region` picks the client's region (`us-east` default, or `eu-west`) and
//! so its coordinator; `via` names a coordinator node outright.
//!
//! **Session tokens**: send the `X-Session-Token` header from the previous
//! answer and a read will return at least the version you last wrote or
//! read for that key, even at level ONE; every answer carries the updated
//! token. Without the header nothing is promised beyond the level.
//!
//! **Causal contexts** (with vector clocks): every answer that names
//! versions carries `X-Causal-Context`, the clock of what the client now
//! has seen. Sent back with a `PUT`, the new value replaces exactly those
//! versions, so read-then-write leaves one value and a merge ends the
//! siblings. A `PUT` without it has seen nothing: it becomes a sibling, and
//! once a coordinator holds [`crate::cluster::MAX_SIBLINGS`] of them it
//! answers 409 until somebody merges.
//!
//! **Time**: the cluster runs on a virtual clock that only moves while a
//! request is being served (or on `/admin/clock/advance`), so latencies in
//! the answers (`latency_ms`) are the simulated ones (a 74 ms cross-region
//! round trip), not how long the HTTP call took. Right after
//! `/admin/partition` the failure detector has not noticed yet: the next
//! request that needs the other side waits for its timeout (504), and only
//! after about 1 s of virtual time do requests fail fast (503).
//!
//! Every response carries an `X-Request-Id` (the client's, if sane, or
//! `req-<n>`) and every request writes one JSON log line with it.
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::{Cl, Cluster, ClusterConfig, OpResult, Outcome, Request as KvRequest};
use crate::http::{json_string, Handler, Request, Response};
use crate::metrics::{
    render_histograms, render_scalar, Histogram, LabeledCounter, LabeledGauge, LogBuffer, LogLine,
};
use crate::session::Session;
use crate::version::{NodeId, Resolution, Ts, VClock};
use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Instant, SystemTime, UNIX_EPOCH};

/// Largest value accepted by `PUT /kv/{key}`.
pub const MAX_VALUE_BYTES: usize = 64 * 1024;
/// Longest key accepted.
pub const MAX_KEY_BYTES: usize = 128;
/// Largest session token accepted (bytes of the header).
pub const MAX_TOKEN_BYTES: usize = 4 * 1024;
/// Entries kept in a causal context. More than the siblings a key can have
/// (8 for each of the 5 coordinators), so a merge always replaces them all.
pub const MAX_CONTEXT_ENTRIES: usize = 64;
/// Virtual time that `POST /admin/clock/advance` runs between two chances
/// for other requests.
pub const ADVANCE_SLICE_MS: u64 = 1_000;
/// Virtual time `POST /admin/anti-entropy` runs after a round so its
/// repairs arrive (6 Merkle levels of cross-region round trips, ~450 ms).
pub const AE_SETTLE_MS: u64 = 1_000;
/// Lines kept by [`KvService::recent_logs`].
pub const LOG_LINES_KEPT: usize = 512;

const ENDPOINTS: [&str; 5] = ["health", "metrics", "kv", "replicas", "admin"];

/// Label for the HTTP request counter: a fixed set, so random paths cannot
/// create new time series (`regression_unbounded_metric_labels_from_random_paths`).
pub fn endpoint(path: &str) -> &'static str {
    let first = path.trim_matches('/').split('/').next().unwrap_or("");
    ENDPOINTS
        .iter()
        .find(|e| **e == first)
        .copied()
        .unwrap_or("other")
}

fn sane_id(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 64
        && s.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_' || b == b'.')
}

/// Keys are 1 to 128 bytes of letters, digits, `_`, `-` and `.` (so they
/// fit in a session token without escaping).
pub fn valid_key(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= MAX_KEY_BYTES
        && s.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_' || b == b'.')
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn ms(us: u64) -> String {
    format!("{:.2}", us as f64 / 1000.0)
}

/// Request metrics kept by the service (the cluster keeps its own counts,
/// read at scrape time).
pub struct ServiceMetrics {
    /// KV requests by `op` (get, put), `cl` and `outcome` (ok, not_found,
    /// unavailable, timeout, conflict).
    pub kv: LabeledCounter,
    /// Simulated latency per consistency level, microseconds.
    pub latency_by_cl: [Histogram; 4],
    /// HTTP requests by endpoint and status code.
    pub http: LabeledCounter,
    /// Wall-clock time to handle one HTTP request, microseconds.
    pub http_latency_us: Histogram,
}

/// The service.
pub struct KvService {
    cluster: Mutex<Cluster>,
    /// Taken before `cluster` and given back once that is held: whoever waits
    /// here is next, so a long `clock/advance` cannot overtake it for ever.
    turn: Mutex<()>,
    /// Which start of the service this is: client numbers begin at 1 again
    /// after a restart, so a context from an earlier run must not count.
    run: u64,
    metrics: ServiceMetrics,
    next_request: AtomicU64,
    next_client: AtomicU64,
    logs: LogBuffer,
    log_to_stderr: AtomicBool,
}

/// Buckets for the simulated request latency: fine around the in-region
/// answers (about 1 to 3 ms) and the cross-region ones (70 to 80 ms, one
/// round trip of 74 ms), up to the 1 s timeout.
pub fn kv_latency() -> Histogram {
    Histogram::new(vec![
        250, 500, 1_000, 1_500, 2_000, 3_000, 5_000, 10_000, 20_000, 50_000, 70_000, 75_000,
        80_000, 90_000, 100_000, 150_000, 250_000, 500_000, 1_000_000, 2_000_000,
    ])
}

/// The fields every admin answer ends with.
fn cluster_state(c: &Cluster) -> String {
    let crashed: Vec<String> = (0..c.nodes())
        .filter(|&n| c.net.crashed(n))
        .map(|n| format!("\"{}\"", c.node_name(n)))
        .collect();
    format!(
        "\"partitioned\":{},\"crashed\":[{}],\"now_ms\":{},\"pending_hints\":{}",
        c.net.partitioned(),
        crashed.join(","),
        ms(c.now()),
        c.pending_hints()
    )
}

fn cl_index(cl: Cl) -> usize {
    Cl::EVERY.iter().position(|c| *c == cl).unwrap_or(0)
}

impl KvService {
    /// Build the service around a cluster.
    pub fn new(cfg: ClusterConfig) -> Self {
        KvService::with_cluster(Cluster::new(cfg))
    }

    /// Build the service around a cluster that has already run.
    pub fn with_cluster(cluster: Cluster) -> Self {
        KvService {
            cluster: Mutex::new(cluster),
            turn: Mutex::new(()),
            run: now_ms(),
            metrics: ServiceMetrics {
                kv: LabeledCounter::new(&["op", "cl", "outcome"]),
                latency_by_cl: [kv_latency(), kv_latency(), kv_latency(), kv_latency()],
                http: LabeledCounter::new(&["endpoint", "status"]),
                http_latency_us: Histogram::latency_us(),
            },
            next_request: AtomicU64::new(0),
            next_client: AtomicU64::new(0),
            logs: LogBuffer::new(LOG_LINES_KEPT),
            log_to_stderr: AtomicBool::new(false),
        }
    }

    /// The lesson's cluster: 3 replicas in us-east, 2 in eu-west.
    pub fn default_service() -> Self {
        KvService::new(ClusterConfig::two_regions())
    }

    /// The cluster (locked).
    pub fn cluster(&self) -> MutexGuard<'_, Cluster> {
        let _turn = self.turn.lock().unwrap_or_else(|e| e.into_inner());
        self.cluster.lock().unwrap_or_else(|e| e.into_inner())
    }

    /// The request metrics.
    pub fn metrics(&self) -> &ServiceMetrics {
        &self.metrics
    }

    /// Also write every log line to standard error.
    pub fn log_to_stderr(&self, on: bool) {
        self.log_to_stderr.store(on, Ordering::Relaxed);
    }

    /// The last [`LOG_LINES_KEPT`] log lines, oldest first.
    pub fn recent_logs(&self) -> Vec<String> {
        self.logs.lines()
    }

    fn log(&self, line: String) {
        if self.log_to_stderr.load(Ordering::Relaxed) {
            eprintln!("{line}");
        }
        self.logs.push(line);
    }

    /// This service as an HTTP handler: request id header, one structured
    /// log line per request, latency histogram.
    pub fn handler(self: Arc<Self>) -> Handler {
        Arc::new(move |req: &Request| {
            let rid = match req.header("x-request-id") {
                Some(id) if sane_id(id) => id.to_string(),
                _ => format!(
                    "req-{}",
                    self.next_request.fetch_add(1, Ordering::Relaxed) + 1
                ),
            };
            let started = Instant::now();
            let resp = self.handle(req);
            let us = started.elapsed().as_micros() as u64;
            let ep = endpoint(&req.path);
            self.metrics.http.add(&[ep, &resp.status.to_string()], 1);
            self.metrics.http_latency_us.observe(us);
            // 404 for a missing key and 503/504 from the cluster are
            // answers about the data, not service errors.
            let level = match resp.status {
                503 | 504 if ep == "kv" => "warn",
                500.. => "error",
                404 if ep == "kv" => "info",
                400.. => "warn",
                _ => "info",
            };
            let mut line = LogLine::new(now_ms(), level, "request")
                .str("request_id", &rid)
                .str("method", &req.method)
                .str("path", &req.path);
            if ep == "kv" {
                line = line.str("cl", req.param("cl").unwrap_or("quorum"));
            }
            for h in ["X-Coordinator", "X-Outcome", "X-Simulated-Latency-Ms"] {
                if let Some((_, v)) = resp.headers.iter().find(|(k, _)| k == h) {
                    let key = h
                        .trim_start_matches("X-")
                        .to_ascii_lowercase()
                        .replace('-', "_");
                    line = line.str(&key, v);
                }
            }
            line = line
                .num("status", resp.status as u64)
                .num("duration_us", us);
            if resp.status >= 400 && !(ep == "kv" && matches!(resp.status, 404 | 503 | 504)) {
                line = line.str("error", &resp.body);
            }
            self.log(line.finish());
            resp.with_header("X-Request-Id", &rid)
        })
    }

    /// Route one request (no sockets needed, so it can be unit-tested).
    pub fn handle(&self, req: &Request) -> Response {
        let segments: Vec<&str> = req.path.trim_matches('/').split('/').collect();
        match (req.method.as_str(), segments.as_slice()) {
            ("GET", ["health"]) => Response::json(200, "{\"status\":\"ok\"}".into()),
            ("GET", ["metrics"]) => Response::text(
                200,
                "text/plain; version=0.0.4; charset=utf-8",
                self.render_metrics(),
            ),
            ("GET", ["kv", key]) => self.kv(key, req, None),
            ("PUT", ["kv", key]) => match String::from_utf8(req.body.clone()) {
                Ok(v) if !v.is_empty() && v.len() <= MAX_VALUE_BYTES => self.kv(key, req, Some(v)),
                Ok(_) => Response::error(400, "the value must be 1 to 65536 bytes"),
                Err(_) => Response::error(400, "the value must be UTF-8 text"),
            },
            ("GET", ["replicas", key]) => self.replicas(key),
            ("POST", ["admin", rest @ ..]) => self.admin(rest, req),
            (_, ["kv", _]) => {
                Response::error(405, "method not allowed").with_header("Allow", "GET, PUT")
            }
            (_, ["health"] | ["metrics"] | ["replicas", _]) => {
                Response::error(405, "method not allowed").with_header("Allow", "GET")
            }
            (_, ["admin", ..]) => {
                Response::error(405, "method not allowed").with_header("Allow", "POST")
            }
            _ => Response::error(404, "no such endpoint"),
        }
    }

    fn kv(&self, key: &str, req: &Request, value: Option<String>) -> Response {
        if !valid_key(key) {
            return Response::error(400, "key must be 1 to 128 letters, digits, '_', '-' or '.'");
        }
        let cl = match req.param("cl") {
            None => Cl::Quorum,
            Some(s) => match Cl::parse(s) {
                Some(cl) => cl,
                None => return Response::error(400, "cl must be one, quorum, all or local_quorum"),
            },
        };
        let mut token = match req.header("x-session-token") {
            None => None,
            Some(t) if t.len() > MAX_TOKEN_BYTES => {
                return Response::error(400, "X-Session-Token is too long")
            }
            Some(t) => match Session::decode(t) {
                Some(tok) if tok.keys().all(|k| valid_key(k)) => Some(tok),
                _ => {
                    return Response::error(
                        400,
                        "X-Session-Token must look like key=micros.node,key=micros.node",
                    )
                }
            },
        };
        let mut cluster = self.cluster();
        let region = match req.param("region") {
            None => 0,
            Some(r) => match cluster.config().regions.iter().position(|n| n == r) {
                Some(i) => i,
                None => {
                    return Response::error(
                        400,
                        &format!(
                            "region must be one of {}",
                            cluster.config().regions.join(", ")
                        ),
                    )
                }
            },
        };
        let via = match req.param("via") {
            None => None,
            Some(n) => match cluster.node_by_name(n) {
                Some(id) => Some(id),
                None => return Response::error(400, "via must name a node (a0, a1, a2, b0, b1)"),
            },
        };
        // A new client number for each request: two writers that read the same
        // context must stay two writers.
        let client = self.next_client.fetch_add(1, Ordering::Relaxed) + 1;
        let clocks = cluster.config().resolution == Resolution::VectorClock;
        let context = match req.header("x-causal-context") {
            Some(c) if clocks => match self.parse_context(c, client) {
                Some(c) => c,
                None => {
                    return Response::error(
                        400,
                        "X-Causal-Context must come from an answer of this running service",
                    )
                }
            },
            _ => VClock::new(),
        };
        let floor = token
            .as_ref()
            .and_then(|t| t.get(key))
            .copied()
            .unwrap_or(Ts::ZERO);
        let mut r = match &value {
            None => KvRequest::get(client, region, key, cl).at_least(floor),
            Some(v) => KvRequest::put(client, region, key, v, cl).with_context(context),
        };
        if let Some(n) = via {
            r = r.via(n);
        }
        let res = cluster.exec(r);
        // Nothing else is waiting for the other finished requests.
        cluster.take_done();
        let coordinator = cluster.node_name(res.coordinator);
        drop(cluster);
        self.record(&res);
        if let (Some(t), true) = (token.as_mut(), res.ok()) {
            let e = t.entry(key.to_string()).or_insert(Ts::ZERO);
            *e = (*e).max(res.ts());
        }
        let outcome = self.outcome_label(&res);
        let mut body = format!(
            "{{\"key\":{},\"op\":\"{}\",\"cl\":\"{}\",\"outcome\":\"{outcome}\",\"coordinator\":\"{coordinator}\",\"latency_ms\":{},\"replicas_answered\":{}",
            json_string(key),
            res.op,
            cl.as_str(),
            ms(res.latency_us()),
            res.answered
        );
        match res.outcome {
            Outcome::Ok if res.op == "get" && !res.versions.is_empty() => {
                let sib: Vec<String> = res.siblings().iter().map(|s| json_string(s)).collect();
                body.push_str(&format!(
                    ",\"value\":{},\"siblings\":[{}],\"ts\":\"{}\",\"repaired\":{}",
                    json_string(&res.value().unwrap_or_default()),
                    sib.join(","),
                    res.ts().encode(),
                    res.repaired
                ));
            }
            Outcome::Ok if res.op == "put" => body.push_str(&format!(",\"ts\":\"{}\"", res.ts().encode())),
            Outcome::Ok => {}
            Outcome::Unavailable if res.answered > 0 => body.push_str(",\"error\":\"no replica that is up has the version in your session token\""),
            Outcome::Conflict => body.push_str(",\"error\":\"too many siblings, nothing was written: GET the key and PUT the merged value with its X-Causal-Context\""),
            Outcome::Unavailable => body.push_str(",\"error\":\"too few replicas believed up for this level: nothing was written or read\""),
            Outcome::Timeout => body.push_str(if res.op == "put" {
                ",\"error\":\"timed out: the write may or may not have been applied\""
            } else {
                ",\"error\":\"timed out waiting for replicas\""
            }),
        }
        body.push('}');
        let status = match (res.outcome, outcome) {
            (Outcome::Ok, "not_found") => 404,
            (Outcome::Ok, _) => 200,
            (Outcome::Unavailable, _) => 503,
            (Outcome::Timeout, _) => 504,
            (Outcome::Conflict, _) => 409,
        };
        let mut resp = Response::json(status, body)
            .with_header("X-Coordinator", &coordinator)
            .with_header("X-Outcome", outcome)
            .with_header("X-Simulated-Latency-Ms", &ms(res.latency_us()));
        if let Some(t) = token {
            let s = Session {
                client,
                region,
                token: t,
                causal: false,
            };
            resp = resp.with_header("X-Session-Token", &s.encode_within(MAX_TOKEN_BYTES, key));
        } else if res.ok() && !res.versions.is_empty() {
            // Start a token for clients that want one.
            resp = resp.with_header("X-Session-Token", &format!("{key}={}", res.ts().encode()));
        }
        if clocks && !res.versions.is_empty() {
            // Also after a write that timed out: whoever repeats it with this
            // context replaces the first try, if that arrived after all.
            let c = res.context_within(MAX_CONTEXT_ENTRIES);
            resp = resp.with_header(
                "X-Causal-Context",
                &format!("{:x}/{}", self.run, c.encode()),
            );
        }
        resp
    }

    /// A context this service handed out before client number `client`. It
    /// may name only writes that exist: a number still to come would make a
    /// later write look seen, and that write would vanish.
    fn parse_context(&self, s: &str, client: u64) -> Option<VClock> {
        let (run, clock) = s.split_once('/')?;
        if run != format!("{:x}", self.run) {
            return None;
        }
        let c = VClock::parse(clock)?;
        let known = c.0.keys().all(|a| (1..client).contains(a));
        (known && c.0.len() <= MAX_CONTEXT_ENTRIES).then_some(c)
    }

    fn outcome_label(&self, r: &OpResult) -> &'static str {
        match r.outcome {
            Outcome::Ok if r.op == "get" && r.versions.is_empty() => "not_found",
            o => o.as_str(),
        }
    }

    fn record(&self, r: &OpResult) {
        self.metrics
            .kv
            .add(&[r.op, r.cl.as_str(), self.outcome_label(r)], 1);
        if matches!(r.outcome, Outcome::Ok | Outcome::Timeout) {
            self.metrics.latency_by_cl[cl_index(r.cl)].observe(r.latency_us());
        }
    }

    fn replicas(&self, key: &str) -> Response {
        if !valid_key(key) {
            return Response::error(400, "key must be 1 to 128 letters, digits, '_', '-' or '.'");
        }
        let c = self.cluster();
        let home = c.ring().replicas(key);
        let nodes: Vec<String> = (0..c.nodes())
            .map(|n| {
                let vs: Vec<String> = c
                    .replica_versions(n, key)
                    .iter()
                    .map(|v| format!("{{\"value\":{},\"ts\":\"{}\"}}", json_string(&v.val.render()), v.ts.encode()))
                    .collect();
                format!(
                    "{{\"node\":\"{}\",\"region\":\"{}\",\"home\":{},\"crashed\":{},\"versions\":[{}]}}",
                    c.node_name(n),
                    c.config().regions[c.region_of(n)],
                    home.contains(&n),
                    c.net.crashed(n),
                    vs.join(",")
                )
            })
            .collect();
        let names: Vec<String> = home
            .iter()
            .map(|&n| format!("\"{}\"", c.node_name(n)))
            .collect();
        Response::json(
            200,
            format!(
                "{{\"key\":{},\"home\":[{}],\"converged\":{},\"partitioned\":{},\"nodes\":[{}]}}",
                json_string(key),
                names.join(","),
                c.converged(key),
                c.net.partitioned(),
                nodes.join(",")
            ),
        )
    }

    fn node_param(&self, c: &Cluster, req: &Request) -> Result<NodeId, Response> {
        req.param("node")
            .and_then(|n| c.node_by_name(n))
            .ok_or_else(|| Response::error(400, "node must name a node (a0, a1, a2, b0, b1)"))
    }

    /// Run the clock forward in slices. Hours of repairs over many keys take
    /// real seconds, and other requests get their turn in between.
    fn advance(&self, req: &Request) -> Response {
        let ms = match req.param("ms").and_then(|v| v.parse::<u64>().ok()) {
            Some(v) if v <= 600_000 => v,
            _ => return Response::error(400, "ms must be an integer from 0 to 600000"),
        };
        let mut left = ms;
        loop {
            let slice = left.min(ADVANCE_SLICE_MS);
            let mut c = self.cluster();
            c.advance(slice);
            c.take_done();
            left -= slice;
            if left == 0 {
                return Response::json(
                    200,
                    format!("{{\"advanced_ms\":{ms},{}}}", cluster_state(&c)),
                );
            }
        }
    }

    fn admin(&self, rest: &[&str], req: &Request) -> Response {
        if let ["clock", "advance"] = rest {
            return self.advance(req);
        }
        let mut c = self.cluster();
        match rest {
            ["partition"] => {
                let groups = match req.param("groups") {
                    None => None,
                    Some(g) => {
                        let parsed: Option<Vec<u32>> = g
                            .split(',')
                            .map(|x| x.parse::<u32>().ok().filter(|v| *v < 16))
                            .collect();
                        match parsed {
                            Some(v) if v.len() == c.nodes() => Some(v),
                            _ => return Response::error(400, &format!("groups must be {} small integers, one per node, like 0,0,0,1,1", c.nodes())),
                        }
                    }
                };
                match groups {
                    Some(g) => c.partition(g),
                    None => c.partition_regions(),
                }
                let lag = c.config().net.detect_ms;
                Response::json(
                    200,
                    format!(
                        "{{{},\"failure_detector_lag_ms\":{lag}}}",
                        cluster_state(&c)
                    ),
                )
            }
            ["heal"] => {
                c.heal();
                Response::json(200, format!("{{{}}}", cluster_state(&c)))
            }
            [action @ ("crash" | "restart")] => match self.node_param(&c, req) {
                Ok(n) => {
                    c.set_crashed(n, *action == "crash");
                    Response::json(200, format!("{{{}}}", cluster_state(&c)))
                }
                Err(e) => e,
            },
            ["anti-entropy"] => {
                // Every reachable pair compares trees now; the repairs travel
                // like any message, so run the clock until they have landed.
                let exchanged = c.anti_entropy_round();
                c.advance(AE_SETTLE_MS);
                c.take_done();
                Response::json(
                    200,
                    format!(
                        "{{\"keys_exchanged\":{exchanged},\"advanced_ms\":{AE_SETTLE_MS},\"divergent_keys\":{},{}}}",
                        c.divergent_keys().len(),
                        cluster_state(&c)
                    ),
                )
            }
            _ => Response::error(404, "no such admin action"),
        }
    }

    /// The metrics in the Prometheus text exposition format.
    pub fn render_metrics(&self) -> String {
        let mut out = String::new();
        self.metrics.kv.render_into(
            &mut out,
            "kv_requests_total",
            "Key-value requests by op (get, put), consistency level and outcome (ok, not_found, unavailable, timeout, conflict).",
        );
        let items: Vec<(&str, &Histogram)> = Cl::EVERY
            .iter()
            .map(|cl| (cl.as_str(), &self.metrics.latency_by_cl[cl_index(*cl)]))
            .collect();
        render_histograms(
            &mut out,
            "kv_request_latency_seconds",
            "Simulated (virtual clock) latency of answered and timed-out requests, by consistency level.",
            "cl",
            &items,
            1e6,
        );
        {
            let c = self.cluster();
            let s = &c.stats;
            let msgs = LabeledCounter::new(&["kind"]);
            for (k, v) in &s.messages {
                msgs.add(&[k], *v);
            }
            msgs.render_into(
                &mut out,
                "kv_replica_messages_total",
                "Messages between nodes by kind.",
            );
            render_scalar(
                &mut out,
                "kv_messages_lost_total",
                "Messages lost to a partition, a crashed node or random loss.",
                "counter",
                (c.net.cut + c.net.dropped) as i64,
            );
            let hints = LabeledCounter::new(&["event"]);
            hints.add(&["stored"], s.hints_stored);
            hints.add(&["delivered"], s.hints_delivered);
            hints.add(&["dropped_window"], s.hints_skipped_window);
            hints.render_into(
                &mut out,
                "kv_hints_total",
                "Hinted handoff: hints stored for replicas that missed a write, delivered later, or not stored because the replica was down longer than the hint window.",
            );
            render_scalar(
                &mut out,
                "kv_hints_pending",
                "Hints waiting for their replica.",
                "gauge",
                c.pending_hints() as i64,
            );
            render_scalar(
                &mut out,
                "kv_sloppy_writes_total",
                "Writes accepted by a fallback node for a down home replica (sloppy quorum).",
                "counter",
                s.fallback_writes as i64,
            );
            render_scalar(
                &mut out,
                "kv_read_repairs_total",
                "Repair writes sent by coordinators after reads that saw replicas disagree.",
                "counter",
                s.read_repairs_sent as i64,
            );
            let rep = LabeledCounter::new(&["cause"]);
            for (k, v) in &s.repaired {
                if *k != "client" {
                    rep.add(&[k], *v);
                }
            }
            rep.render_into(
                &mut out,
                "kv_replicas_repaired_total",
                "Replica copies brought up to date, by mechanism.",
            );
            render_scalar(
                &mut out,
                "kv_anti_entropy_sessions_total",
                "Merkle-tree comparisons between two nodes.",
                "counter",
                s.ae_sessions as i64,
            );
            render_scalar(
                &mut out,
                "kv_anti_entropy_keys_total",
                "Keys exchanged by anti-entropy.",
                "counter",
                s.ae_keys as i64,
            );
            let up = LabeledGauge::new(&["node", "region"]);
            for n in 0..c.nodes() {
                up.set(
                    &[&c.node_name(n), &c.config().regions[c.region_of(n)]],
                    i64::from(!c.net.crashed(n)),
                );
            }
            up.render_into(
                &mut out,
                "kv_node_up",
                "1 if the node is running (crash state, not reachability).",
            );
            render_scalar(
                &mut out,
                "kv_partitioned",
                "1 while the network is partitioned.",
                "gauge",
                i64::from(c.net.partitioned()),
            );
            render_scalar(
                &mut out,
                "kv_divergent_keys",
                "Keys whose home replicas do not all hold the same versions.",
                "gauge",
                c.divergent_keys().len() as i64,
            );
            render_scalar(
                &mut out,
                "kv_virtual_clock_milliseconds",
                "The cluster's virtual clock.",
                "gauge",
                (c.now() / 1000) as i64,
            );
        }
        self.metrics.http.render_into(
            &mut out,
            "kv_http_requests_total",
            "HTTP requests by endpoint and status.",
        );
        self.metrics.http_latency_us.render(
            &mut out,
            "kv_http_request_duration_seconds",
            "Wall-clock time to handle one HTTP request.",
            1e6,
        );
        out
    }
}

/// Parse a token header into a map (for clients and tests).
pub fn parse_token(s: &str) -> Option<BTreeMap<String, Ts>> {
    Session::decode(s)
}

#[cfg(test)]
mod tests {
    use super::*;

    pub(crate) fn req(method: &str, path: &str, body: &str) -> Request {
        req_h(method, path, body, &[])
    }

    fn req_h(method: &str, path: &str, body: &str, headers: &[(&str, &str)]) -> Request {
        let (p, q) = path.split_once('?').unwrap_or((path, ""));
        Request {
            method: method.into(),
            path: p.into(),
            query: q
                .split('&')
                .filter(|s| !s.is_empty())
                .map(|kv| {
                    let (k, v) = kv.split_once('=').unwrap_or((kv, ""));
                    (k.to_string(), v.to_string())
                })
                .collect(),
            headers: headers
                .iter()
                .map(|(k, v)| (k.to_ascii_lowercase(), v.to_string()))
                .collect(),
            body: body.as_bytes().to_vec(),
        }
    }

    fn svc() -> KvService {
        KvService::new(ClusterConfig {
            anti_entropy_ms: None,
            ..ClusterConfig::two_regions()
        })
    }

    fn header<'a>(r: &'a Response, name: &str) -> Option<&'a str> {
        r.headers
            .iter()
            .find(|(k, _)| k == name)
            .map(|(_, v)| v.as_str())
    }

    #[test]
    fn put_then_get_at_every_level() {
        let s = svc();
        let r = s.handle(&req("PUT", "/kv/user.1?cl=quorum", "hello"));
        assert_eq!(r.status, 200, "{}", r.body);
        assert!(r.body.contains("\"outcome\":\"ok\""), "{}", r.body);
        for cl in ["one", "quorum", "all", "local_quorum"] {
            let r = s.handle(&req("GET", &format!("/kv/user.1?cl={cl}"), ""));
            assert_eq!(r.status, 200, "{cl}: {}", r.body);
            assert!(r.body.contains("\"value\":\"hello\""), "{cl}: {}", r.body);
        }
        let r = s.handle(&req("GET", "/kv/nobody", ""));
        assert_eq!(r.status, 404, "{}", r.body);
        let m = s.render_metrics();
        assert!(
            m.contains("kv_requests_total{op=\"put\",cl=\"quorum\",outcome=\"ok\"} 1\n"),
            "{m}"
        );
        assert!(
            m.contains("kv_requests_total{op=\"get\",cl=\"quorum\",outcome=\"not_found\"} 1\n"),
            "{m}"
        );
        assert!(
            m.contains("kv_request_latency_seconds_count{cl=\"all\"} 1\n"),
            "{m}"
        );
    }

    #[test]
    fn a_partition_refuses_quorum_in_the_minority_and_accepts_one() {
        let s = svc();
        s.handle(&req("PUT", "/kv/k?cl=all", "v1"));
        assert_eq!(s.handle(&req("POST", "/admin/partition", "")).status, 200);
        // Let the failure detector notice.
        s.handle(&req("POST", "/admin/clock/advance?ms=2000", ""));
        let r = s.handle(&req("PUT", "/kv/k?cl=quorum&region=eu-west", "v2"));
        assert_eq!(r.status, 503, "{}", r.body);
        let r = s.handle(&req("PUT", "/kv/k?cl=one&region=eu-west", "v3"));
        assert_eq!(r.status, 200, "{}", r.body);
        let r = s.handle(&req("PUT", "/kv/k?cl=quorum&region=us-east", "v4"));
        assert_eq!(r.status, 200, "{}", r.body);
        let r = s.handle(&req("GET", "/kv/k?cl=local_quorum&region=eu-west", ""));
        assert!(r.body.contains("\"value\":\"v3\""), "{}", r.body);
        let m = s.render_metrics();
        assert!(m.contains("kv_partitioned 1\n"), "{m}");
        assert!(
            m.contains("kv_requests_total{op=\"put\",cl=\"quorum\",outcome=\"unavailable\"} 1\n"),
            "{m}"
        );
        s.handle(&req("POST", "/admin/heal", ""));
        s.handle(&req("POST", "/admin/clock/advance?ms=3000", ""));
        let r = s.handle(&req("GET", "/kv/k?cl=all", ""));
        assert!(r.body.contains("\"value\":\"v4\""), "{}", r.body);
    }

    #[test]
    fn the_session_token_forces_a_fresh_read_at_level_one() {
        let s = svc();
        s.cluster().net.set_link_delay(3, 4, 300_000);
        let w = s.handle(&req("PUT", "/kv/k?cl=one&via=b0", "v1"));
        let tok = header(&w, "X-Session-Token").expect("token").to_string();
        let plain = s.handle(&req("GET", "/kv/k?cl=one&via=b1", ""));
        assert_eq!(plain.status, 404, "{}", plain.body);
        let r = s.handle(&req_h(
            "GET",
            "/kv/k?cl=one&via=b1",
            "",
            &[("X-Session-Token", &tok)],
        ));
        assert!(r.body.contains("\"value\":\"v1\""), "{}", r.body);
    }

    #[test]
    fn bad_requests() {
        let s = svc();
        for (m, p, b, code) in [
            ("GET", "/kv/a%2Fb", "", 400),
            ("GET", "/kv/k?cl=two", "", 400),
            ("GET", "/kv/k?region=mars", "", 400),
            ("GET", "/kv/k?via=z9", "", 400),
            ("PUT", "/kv/k", "", 400),
            ("DELETE", "/kv/k", "", 405),
            ("POST", "/health", "", 405),
            ("GET", "/admin/heal", "", 405),
            ("POST", "/admin/nothing", "", 404),
            ("POST", "/admin/crash?node=q", "", 400),
            ("POST", "/admin/partition?groups=0,1", "", 400),
            ("POST", "/admin/clock/advance?ms=-1", "", 400),
            ("GET", "/nope", "", 404),
        ] {
            assert_eq!(s.handle(&req(m, p, b)).status, code, "{m} {p}");
        }
        let r = s.handle(&req_h(
            "GET",
            "/kv/k",
            "",
            &[("X-Session-Token", "garbage")],
        ));
        assert_eq!(r.status, 400);
    }

    #[test]
    fn endpoint_labels_are_bounded() {
        assert_eq!(endpoint("/kv/1"), "kv");
        assert_eq!(endpoint("/random/junk"), "other");
        assert!(valid_key("a.b-c_1"));
        assert!(!valid_key(""));
        assert!(!valid_key("a/b"));
    }
}
