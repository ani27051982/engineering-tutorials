//! The cache service: a small fleet (several application instances, each
//! with its own L1, sharing one L2 cluster and one database) behind a
//! JSON-over-HTTP API.
//!
//! | Method and path | Answer |
//! |---|---|
//! | `GET /health` | `{"status":"ok"}` |
//! | `GET /items/{id}?instance=N` | `200 {"id":42,"version":1,"value":"item-42 v1","source":"db","coalesced":false,"instance":0}`; `404` (negative-cached) if the item does not exist; the level is also in `X-Cache-Source` |
//! | `PUT /items/{id}?instance=N` (body: the new value) | `200 {"id":42,"version":2,"instance":0,"invalidations_lost":0}` |
//! | `GET /inspect/{id}` | the version each level holds: database, every L2 node, every instance's L1 |
//! | `GET /metrics` | Prometheus text: reads by level, lookups by level and result, database queries, L2 requests per node, invalidations, stale fills refused, a latency histogram |
//! | `POST /admin/l2/fail?node=N`, `POST /admin/l2/recover?node=N` | kill an L2 node / bring it back empty |
//! | `POST /admin/bus/drop?instance=N&count=K` | lose the next K invalidations to instance N |
//! | `POST /admin/db/hold`, `POST /admin/db/release`, `POST /admin/db/latency?ms=N` | hold database queries (to see coalescing) or slow them down |
//! | `POST /admin/clock/advance?ms=N` | move the service's clock forward (expire TTLs without waiting) |
//!
//! Every response carries an `X-Request-Id` (the client's, if sane, or
//! `req-<n>`) and every request writes one JSON log line with it.
//!
//! Author: Animesh Kumar Dubey

use crate::fleet::{Fleet, FleetConfig, ReadResult};
use crate::http::{json_string, Handler, Request, Response};
use crate::l1::L1Config;
use crate::l2::L2Config;
use crate::metrics::{render_scalar, Histogram, LabeledCounter, LabeledGauge, LogBuffer, LogLine};
use std::io::Write as _;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;
use std::time::{Instant, SystemTime, UNIX_EPOCH};

/// Largest value accepted by `PUT /items/{id}`.
pub const MAX_VALUE_BYTES: usize = 64 * 1024;

/// The service's default fleet: 4 instances, each with a W-TinyLFU L1 of
/// 1,000 entries (10 s TTL), an L2 of 3 nodes with 2 copies of each key,
/// and a catalog of a million items.
pub fn default_fleet() -> FleetConfig {
    FleetConfig {
        instances: 4,
        l1: Some(L1Config {
            capacity: 1_000,
            ..L1Config::default()
        }),
        l2: L2Config {
            nodes: 3,
            capacity_per_node: 10_000,
            replicas: 2,
            ..L2Config::default()
        },
        ..FleetConfig::default()
    }
}

/// The value of item `id` before anyone writes it.
pub fn seed_value(id: u64) -> String {
    format!("item-{id} v1")
}

/// HTTP-level metrics.
pub struct ServiceMetrics {
    /// HTTP requests by endpoint and status code.
    pub requests: LabeledCounter,
    /// Request latency in microseconds (rendered in seconds).
    pub latency_us: Histogram,
}

/// The service.
pub struct CacheService {
    fleet: Fleet<String>,
    started: Instant,
    clock_offset_us: AtomicU64,
    metrics: ServiceMetrics,
    next_request: AtomicU64,
    logs: LogBuffer,
    log_to_stderr: AtomicBool,
}

/// Lines kept by [`CacheService::recent_logs`].
pub const LOG_LINES_KEPT: usize = 512;

const ENDPOINTS: [&str; 5] = ["health", "metrics", "items", "inspect", "admin"];

fn endpoint(path: &str) -> &'static str {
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

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn opt_json(v: Option<u64>) -> String {
    v.map_or("null".to_string(), |v| v.to_string())
}

impl CacheService {
    /// Build the service.
    pub fn new(cfg: FleetConfig) -> Self {
        CacheService {
            fleet: Fleet::new(cfg, seed_value),
            started: Instant::now(),
            clock_offset_us: AtomicU64::new(0),
            metrics: ServiceMetrics {
                requests: LabeledCounter::new(&["endpoint", "status"]),
                latency_us: Histogram::latency_us(),
            },
            next_request: AtomicU64::new(0),
            logs: LogBuffer::new(LOG_LINES_KEPT),
            log_to_stderr: AtomicBool::new(false),
        }
    }

    /// The fleet behind the service.
    pub fn fleet(&self) -> &Fleet<String> {
        &self.fleet
    }

    /// The HTTP metrics.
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

    /// The service clock: time since start plus any advance, microseconds.
    pub fn now_us(&self) -> u64 {
        self.started.elapsed().as_micros() as u64 + self.clock_offset_us.load(Ordering::Relaxed)
    }

    fn log(&self, line: String) {
        if self.log_to_stderr.load(Ordering::Relaxed) {
            // Not `eprintln!`: it panics when nobody reads standard error any
            // more, and a lost log line must not cost the client its answer.
            let _ = writeln!(std::io::stderr(), "{line}");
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
            self.metrics
                .requests
                .add(&[endpoint(&req.path), &resp.status.to_string()], 1);
            self.metrics.latency_us.observe(us);
            // A 404 for a missing item is a normal answer, not an error.
            let level = match resp.status {
                500.. => "error",
                404 if endpoint(&req.path) == "items" => "info",
                400.. => "warn",
                _ => "info",
            };
            let mut line = LogLine::new(now_ms(), level, "request")
                .str("request_id", &rid)
                .str("method", &req.method)
                .str("path", &req.path);
            if let Some(i) = req.param("instance") {
                line = line.str("instance", i);
            }
            if let Some((_, src)) = resp.headers.iter().find(|(k, _)| k == "X-Cache-Source") {
                line = line.str("source", src);
            }
            line = line
                .num("status", resp.status as u64)
                .num("duration_us", us);
            if resp.status >= 400 && resp.status != 404 {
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
            ("GET", ["items", id]) => self.get_item(id, req),
            ("PUT", ["items", id]) => self.put_item(id, req),
            ("GET", ["inspect", id]) => self.inspect(id),
            ("POST", ["admin", rest @ ..]) => self.admin(rest, req),
            (_, ["items", _]) => {
                Response::error(405, "method not allowed").with_header("Allow", "GET, PUT")
            }
            (_, ["health"] | ["metrics"] | ["inspect", _]) => {
                Response::error(405, "method not allowed").with_header("Allow", "GET")
            }
            (_, ["admin", ..]) => {
                Response::error(405, "method not allowed").with_header("Allow", "POST")
            }
            _ => Response::error(404, "no such endpoint"),
        }
    }

    fn parse_id(id: &str) -> Result<u64, Response> {
        match id.parse::<u64>() {
            Ok(v) if v > 0 => Ok(v),
            _ => Err(Response::error(400, "id must be a positive integer")),
        }
    }

    fn instance(&self, req: &Request) -> Result<usize, Response> {
        match req.param("instance") {
            None => Ok(0),
            Some(s) => match s.parse::<usize>() {
                Ok(i) if i < self.fleet.instances() => Ok(i),
                _ => Err(Response::error(
                    400,
                    &format!("instance must be 0 to {}", self.fleet.instances() - 1),
                )),
            },
        }
    }

    fn get_item(&self, id: &str, req: &Request) -> Response {
        let (id, inst) = match (Self::parse_id(id), self.instance(req)) {
            (Ok(id), Ok(i)) => (id, i),
            (Err(e), _) | (_, Err(e)) => return e,
        };
        let r: ReadResult<String> = self.fleet.read(inst, id, self.now_us());
        let src = r.source.as_str();
        match r.value {
            Some(v) => Response::json(
                200,
                format!(
                    "{{\"id\":{id},\"version\":{},\"value\":{},\"source\":\"{src}\",\"coalesced\":{},\"instance\":{inst}}}",
                    r.version,
                    json_string(&v),
                    r.coalesced
                ),
            ),
            None => Response::json(
                404,
                format!(
                    "{{\"error\":\"no such item\",\"id\":{id},\"source\":\"{src}\",\"coalesced\":{},\"instance\":{inst}}}",
                    r.coalesced
                ),
            ),
        }
        .with_header("X-Cache-Source", src)
    }

    fn put_item(&self, id: &str, req: &Request) -> Response {
        let (id, inst) = match (Self::parse_id(id), self.instance(req)) {
            (Ok(id), Ok(i)) => (id, i),
            (Err(e), _) | (_, Err(e)) => return e,
        };
        let Ok(value) = String::from_utf8(req.body.clone()) else {
            return Response::error(400, "the value must be UTF-8 text");
        };
        if value.is_empty() || value.len() > MAX_VALUE_BYTES {
            return Response::error(400, "the value must be 1 to 65536 bytes");
        }
        let (version, lost) = self.fleet.write(inst, id, value, self.now_us());
        Response::json(
            200,
            format!(
                "{{\"id\":{id},\"version\":{version},\"instance\":{inst},\"invalidations_lost\":{lost}}}"
            ),
        )
    }

    fn inspect(&self, id: &str) -> Response {
        let id = match Self::parse_id(id) {
            Ok(id) => id,
            Err(e) => return e,
        };
        let now = self.now_us();
        let db = self.fleet.db().version(id);
        let l2 = self.fleet.l2();
        let owners = l2.ring().owners(id, l2.config().replicas);
        let nodes: Vec<String> = (0..l2.node_count())
            .map(|n| {
                let v = l2
                    .peek(n, id)
                    .filter(|e| e.expires_us > now)
                    .map(|e| e.version);
                format!(
                    "{{\"node\":{n},\"up\":{},\"owner\":{},\"version\":{}}}",
                    l2.is_up(n),
                    owners.contains(&n),
                    opt_json(v)
                )
            })
            .collect();
        drop(l2);
        let l1: Vec<String> = (0..self.fleet.instances())
            .map(|i| {
                let c = self.fleet.l1(i);
                let v = c.peek(id).filter(|e| e.expires_us > now).map(|e| e.version);
                format!("{{\"instance\":{i},\"version\":{}}}", opt_json(v))
            })
            .collect();
        Response::json(
            200,
            format!(
                "{{\"id\":{id},\"db\":{{\"version\":{db}}},\"l2\":[{}],\"l1\":[{}]}}",
                nodes.join(","),
                l1.join(",")
            ),
        )
    }

    fn admin(&self, rest: &[&str], req: &Request) -> Response {
        let num = |name: &str, max: u64| -> Result<u64, Response> {
            match req.param(name).and_then(|v| v.parse::<u64>().ok()) {
                Some(v) if v <= max => Ok(v),
                _ => Err(Response::error(
                    400,
                    &format!("{name} must be an integer from 0 to {max}"),
                )),
            }
        };
        let ok = |body: String| Response::json(200, body);
        match rest {
            ["l2", action @ ("fail" | "recover")] => {
                let nodes = self.fleet.l2().node_count() as u64;
                let node = match num("node", nodes - 1) {
                    Ok(n) => n as usize,
                    Err(e) => return e,
                };
                let now = self.now_us();
                let mut l2 = self.fleet.l2();
                if *action == "fail" {
                    l2.fail(node, now);
                } else {
                    l2.recover(node, now);
                }
                ok(format!("{{\"node\":{node},\"up\":{}}}", l2.is_up(node)))
            }
            ["bus", "drop"] => {
                let max = self.fleet.instances() as u64 - 1;
                match (num("instance", max), num("count", 1_000_000)) {
                    (Ok(i), Ok(c)) => {
                        self.fleet.bus().drop_next(i as usize, c);
                        ok(format!("{{\"instance\":{i},\"drop_next\":{c}}}"))
                    }
                    (Err(e), _) | (_, Err(e)) => e,
                }
            }
            ["db", "hold"] => {
                self.fleet.hold_db();
                ok("{\"db\":\"held\"}".into())
            }
            ["db", "release"] => {
                self.fleet.release_db();
                ok("{\"db\":\"released\"}".into())
            }
            ["db", "latency"] => match num("ms", 60_000) {
                Ok(ms) => {
                    self.fleet.set_db_latency_ms(ms);
                    ok(format!("{{\"db_latency_ms\":{ms}}}"))
                }
                Err(e) => e,
            },
            ["clock", "advance"] => match num("ms", 86_400_000) {
                Ok(ms) => {
                    self.clock_offset_us.fetch_add(ms * 1000, Ordering::Relaxed);
                    ok(format!(
                        "{{\"advanced_ms\":{ms},\"now_ms\":{}}}",
                        self.now_us() / 1000
                    ))
                }
                Err(e) => e,
            },
            _ => Response::error(404, "no such admin action"),
        }
    }

    /// The metrics in the Prometheus text exposition format.
    pub fn render_metrics(&self) -> String {
        let f = &self.fleet;
        let s = f.stats();
        let mut out = String::new();
        let reads = LabeledCounter::new(&["source"]);
        reads.add(&["l1"], s.from_l1.load(Ordering::Relaxed));
        reads.add(&["l2"], s.from_l2.load(Ordering::Relaxed));
        reads.add(&["db"], s.from_db.load(Ordering::Relaxed));
        reads.render_into(
            &mut out,
            "mlc_reads_total",
            "Reads by the level that answered them (l1, l2, db).",
        );
        render_scalar(
            &mut out,
            "mlc_coalesced_reads_total",
            "Reads that waited for another read's fetch of the same key on the same instance.",
            "counter",
            s.coalesced.load(Ordering::Relaxed) as i64,
        );
        let lookups = LabeledCounter::new(&["level", "result"]);
        lookups.add(&["l1", "hit"], f.l1_total(|x| x.hits));
        lookups.add(&["l1", "negative_hit"], f.l1_total(|x| x.negative_hits));
        lookups.add(&["l1", "miss"], f.l1_total(|x| x.misses));
        lookups.add(&["l2", "hit"], s.l2_hits.load(Ordering::Relaxed));
        lookups.add(
            &["l2", "negative_hit"],
            s.l2_negative_hits.load(Ordering::Relaxed),
        );
        lookups.add(&["l2", "miss"], s.l2_misses.load(Ordering::Relaxed));
        lookups.render_into(
            &mut out,
            "mlc_lookups_total",
            "Cache lookups by level and result (hit, negative_hit, miss).",
        );
        let (db_reads, db_writes) = {
            let db = f.db();
            (db.reads(), db.writes())
        };
        render_scalar(
            &mut out,
            "mlc_db_queries_total",
            "Database reads.",
            "counter",
            db_reads as i64,
        );
        render_scalar(
            &mut out,
            "mlc_db_writes_total",
            "Database writes.",
            "counter",
            db_writes as i64,
        );
        {
            let l2 = f.l2();
            let req = LabeledCounter::new(&["node"]);
            let to = LabeledCounter::new(&["node"]);
            let up = LabeledGauge::new(&["node"]);
            let entries = LabeledGauge::new(&["node"]);
            for n in 0..l2.node_count() {
                let id = n.to_string();
                let st = l2.node_stats(n);
                req.add(&[&id], st.requests);
                to.add(&[&id], st.timeouts);
                up.set(&[&id], l2.is_up(n) as i64);
                entries.set(&[&id], l2.node_len(n) as i64);
            }
            req.render_into(
                &mut out,
                "mlc_l2_requests_total",
                "Network requests to each L2 node.",
            );
            to.render_into(
                &mut out,
                "mlc_l2_timeouts_total",
                "Requests to an L2 node that was down and not yet detected.",
            );
            up.render_into(&mut out, "mlc_l2_node_up", "1 if the L2 node is up.");
            entries.render_into(&mut out, "mlc_l2_entries", "Entries held by each L2 node.");
        }
        let l1_entries = LabeledGauge::new(&["instance"]);
        let l1_bytes = LabeledGauge::new(&["instance"]);
        for i in 0..f.instances() {
            let c = f.l1(i);
            let id = i.to_string();
            l1_entries.set(&[&id], c.len() as i64);
            l1_bytes.set(&[&id], c.memory_bytes() as i64);
        }
        l1_entries.render_into(
            &mut out,
            "mlc_l1_entries",
            "Entries in each instance's near cache.",
        );
        l1_bytes.render_into(
            &mut out,
            "mlc_l1_memory_bytes",
            "Estimated memory of each instance's near cache (values, overhead, sketch).",
        );
        render_scalar(
            &mut out,
            "mlc_l1_evictions_total",
            "L1 entries evicted for capacity, all instances.",
            "counter",
            f.l1_total(|x| x.evictions) as i64,
        );
        render_scalar(
            &mut out,
            "mlc_l1_admission_rejected_total",
            "Keys W-TinyLFU did not admit to the main area, all instances.",
            "counter",
            f.l1_total(|x| x.rejected_admission) as i64,
        );
        let stale = LabeledCounter::new(&["level"]);
        stale.add(&["l1"], f.l1_total(|x| x.rejected_older));
        stale.add(&["l2"], s.l2_rejected_older.load(Ordering::Relaxed));
        stale.render_into(
            &mut out,
            "mlc_fills_rejected_older_total",
            "Cache fills refused because the cache held (or had been told of) a newer version.",
        );
        let inv = LabeledCounter::new(&["event"]);
        {
            let bus = f.bus();
            let b = bus.stats();
            inv.add(&["published"], b.published);
            inv.add(&["delivered"], b.delivered);
            inv.add(&["dropped"], b.dropped);
        }
        inv.add(&["applied"], f.l1_total(|x| x.invalidations_applied));
        inv.add(&["ignored"], f.l1_total(|x| x.invalidations_ignored));
        inv.render_into(
            &mut out,
            "mlc_invalidations_total",
            "Invalidation messages published, delivered, dropped, and applied or ignored by the near caches.",
        );
        let waiting: u64 = (0..f.instances()).map(|i| f.flights(i).waiting()).sum();
        render_scalar(
            &mut out,
            "mlc_coalesce_waiting",
            "Reads waiting right now for another read's fetch.",
            "gauge",
            waiting as i64,
        );
        self.metrics.requests.render_into(
            &mut out,
            "mlc_http_requests_total",
            "HTTP requests by endpoint and status.",
        );
        self.metrics.latency_us.render(
            &mut out,
            "mlc_request_duration_seconds",
            "Time to handle one request.",
            1e6,
        );
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn req(method: &str, path: &str, body: &str) -> Request {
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
            headers: vec![],
            body: body.as_bytes().to_vec(),
        }
    }

    fn svc() -> CacheService {
        CacheService::new(default_fleet())
    }

    #[test]
    fn read_write_and_metrics() {
        let s = svc();
        let r = s.handle(&req("GET", "/items/42", ""));
        assert_eq!(r.status, 200, "{}", r.body);
        assert!(r.body.contains("\"source\":\"db\""), "{}", r.body);
        let r = s.handle(&req("GET", "/items/42", ""));
        assert!(r.body.contains("\"source\":\"l1\""), "{}", r.body);
        let r = s.handle(&req("PUT", "/items/42?instance=1", "hello"));
        assert_eq!(
            r.body,
            "{\"id\":42,\"version\":2,\"instance\":1,\"invalidations_lost\":0}"
        );
        let r = s.handle(&req("GET", "/items/42", ""));
        assert!(
            r.body
                .contains("\"version\":2,\"value\":\"hello\",\"source\":\"l2\""),
            "{}",
            r.body
        );
        let m = s.render_metrics();
        assert!(m.contains("mlc_reads_total{source=\"l1\"} 1\n"), "{m}");
        assert!(m.contains("mlc_db_queries_total 1\n"));
        assert!(m.contains("mlc_invalidations_total{event=\"delivered\"} 3\n"));
        assert!(m.contains("mlc_invalidations_total{event=\"applied\"} 1\n"));
    }

    #[test]
    fn bad_requests() {
        let s = svc();
        for (m, p, b, code) in [
            ("GET", "/items/abc", "", 400),
            ("GET", "/items/0", "", 400),
            ("GET", "/items/1?instance=9", "", 400),
            ("PUT", "/items/1", "", 400),
            ("DELETE", "/items/1", "", 405),
            ("POST", "/health", "", 405),
            ("GET", "/admin/db/hold", "", 405),
            ("POST", "/admin/nothing", "", 404),
            ("POST", "/admin/l2/fail?node=7", "", 400),
            ("POST", "/admin/bus/drop?instance=1", "", 400),
            ("GET", "/nope", "", 404),
        ] {
            assert_eq!(s.handle(&req(m, p, b)).status, code, "{m} {p}");
        }
    }

    #[test]
    fn missing_items_are_negative_cached() {
        let s = svc();
        let r = s.handle(&req("GET", "/items/9999999", ""));
        assert_eq!(r.status, 404);
        let r = s.handle(&req("GET", "/items/9999999", ""));
        assert!(r.body.contains("\"source\":\"l1\""), "{}", r.body);
        assert_eq!(s.fleet().db().reads(), 1);
    }

    #[test]
    fn the_clock_can_be_advanced_to_expire_l1() {
        let s = svc();
        s.handle(&req("GET", "/items/5", ""));
        let r = s.handle(&req("POST", "/admin/clock/advance?ms=12000", ""));
        assert_eq!(r.status, 200);
        let r = s.handle(&req("GET", "/items/5", ""));
        assert!(r.body.contains("\"source\":\"l2\""), "{}", r.body);
    }

    #[test]
    fn endpoint_labels_are_bounded() {
        assert_eq!(endpoint("/items/1"), "items");
        assert_eq!(endpoint("/random/junk"), "other");
        assert!(sane_id("req-1.a_b"));
        assert!(!sane_id(""));
    }
}
