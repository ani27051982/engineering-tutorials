//! The HTTP front end: a simulated cluster behind a small JSON API.
//!
//! | Method and path | Does |
//! |---|---|
//! | `GET /kv/<key>` | read: `{"key", "values", "context", "answered_by", "repaired"}`; 404 if no live value |
//! | `PUT /kv/<key>` | write the body as the value; send the last read's context in `X-Context` |
//! | `DELETE /kv/<key>` | write a tombstone (also takes `X-Context`) |
//! | `GET /ring/<key>` | the key's ring position and preference list |
//! | `GET /nodes` | every node: up or down, keys, hints, SSTables, WAL bytes; plus N, R, W |
//! | `GET /metrics` | Prometheus text: requests, operations by consistency level, quorum failures, hints, read repairs, latency histogram, per-node storage gauges |
//! | `POST /admin/fail/<node>`, `/admin/recover/<node>`, `/admin/wipe/<node>` | failure injection |
//! | `POST /admin/crash/<node>?keep_unsynced=B` | kill the process: memtable lost, WAL replayed on recover |
//! | `POST /admin/handoff` | deliver hints to recovered replicas |
//! | `POST /admin/anti-entropy` | one Merkle-tree sweep over every pair of up nodes |
//! | `POST /admin/quorum?r=R&w=W` | change R and W |
//! | `POST /admin/add-node/<node>`, `/admin/remove-node/<node>` | membership change with streaming |
//! | `POST /admin/compact` | major compaction on every node |
//! | `POST /admin/advance?ms=M` | move virtual time forward (tombstone grace periods) |
//!
//! `GET`, `PUT` and `DELETE` on `/kv/<key>` take `?consistency=one|quorum|all`
//! to override R or W for that request. `PUT` and `DELETE` also take
//! `?coordinator=<node>` to pick which replica coordinates (that is how the
//! tests make two clients write concurrently). The context is the vector
//! clock's text form, `a:2,b:1` (with a gap: `a:1+3`); reads return it both in the body and in an
//! `X-Context` header, so a `curl` user can copy it into the next write.
//!
//! Every response to a request that parses carries an `X-Request-Id` (the
//! client's, if it sent a valid one, else `req-<n>`), and every such request
//! writes one JSON log line with it. Nothing here checks who is asking: the
//! admin paths are as open as the data, so keep the port on loopback.
//!
//! Status codes: `400` bad context, consistency level, empty key, a value
//! that is not UTF-8, or a coordinator that is not a replica; `404` unknown
//! node or endpoint, or a key with no live value; `405` wrong method; `409`
//! a write that would leave more than 32 concurrent versions; `503` quorum
//! not met or the chosen node is down. [`crate::http`] itself answers `400`,
//! `408`, `411`, `413`, `431` and `503` for requests it cannot read or has
//! no room for; those never get here, so they have no id and no log line.
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::{Cluster, Consistency, KvError, ReadReport, RebalanceReport, WriteReport};
use crate::http::{json_string, Handler, Request, Response};
use crate::metrics::{
    render_gauge_family, render_scalar, Counter, Histogram, LabeledCounter, LogBuffer, LogLine,
};
use crate::ring::Ring;
use crate::vclock::VClock;
use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Instant, SystemTime, UNIX_EPOCH};

/// The service's own metrics (served on `GET /metrics`).
pub struct ServiceMetrics {
    /// Requests by endpoint and status code.
    pub requests: LabeledCounter,
    /// Key operations by `op` (get, put, delete), consistency level and
    /// outcome (`ok`, `not_found`, `conflict`, `unavailable`,
    /// `bad_request`).
    pub operations: LabeledCounter,
    /// Quorum failures by operation (`read`, `write`).
    pub quorum_failures: LabeledCounter,
    /// Copies of writes kept as hints for a down replica.
    pub hinted_writes: Counter,
    /// Replicas fixed by read repair.
    pub read_repairs: Counter,
    /// Reads that returned more than one version.
    pub sibling_reads: Counter,
    /// Request latency in microseconds (rendered in seconds).
    pub latency_us: Histogram,
}

impl ServiceMetrics {
    fn new() -> Self {
        ServiceMetrics {
            requests: LabeledCounter::new(&["endpoint", "status"]),
            operations: LabeledCounter::new(&["op", "consistency", "outcome"]),
            quorum_failures: LabeledCounter::new(&["op"]),
            hinted_writes: Counter::default(),
            read_repairs: Counter::default(),
            sibling_reads: Counter::default(),
            latency_us: Histogram::latency_us(),
        }
    }
}

/// Lines kept by [`KvService::recent_logs`].
pub const LOG_LINES_KEPT: usize = 512;

/// A cluster shared by the server's connection threads.
pub struct KvService {
    cluster: Mutex<Cluster>,
    metrics: ServiceMetrics,
    next_request: AtomicU64,
    logs: LogBuffer,
    log_to_stderr: AtomicBool,
}

fn list(items: &[String]) -> String {
    format!(
        "[{}]",
        items
            .iter()
            .map(|s| json_string(s))
            .collect::<Vec<_>>()
            .join(",")
    )
}

fn error_response(e: &KvError) -> Response {
    match e {
        KvError::Quorum { needed, got, .. } => Response::json(
            503,
            format!(
                "{{\"error\":{},\"needed\":{needed},\"got\":{got}}}",
                json_string(&e.to_string())
            ),
        )
        .with_header("Retry-After", "1"),
        KvError::NodeDown(_) => {
            Response::error(503, &e.to_string()).with_header("Retry-After", "1")
        }
        KvError::UnknownNode(_) => Response::error(404, &e.to_string()),
        KvError::TooManySiblings(_) => Response::error(409, &e.to_string()),
        KvError::NotAReplica { .. }
        | KvError::EmptyKey
        | KvError::BadContext(_)
        | KvError::InvalidConfig(_) => Response::error(400, &e.to_string()),
    }
}

fn outcome(status: u16) -> &'static str {
    match status {
        200 => "ok",
        404 => "not_found",
        409 => "conflict",
        503 => "unavailable",
        _ => "bad_request",
    }
}

/// The `endpoint` label for a request (a fixed set, so a client cannot
/// create unbounded label values by requesting random paths).
fn endpoint(req: &Request) -> &'static str {
    let p = req.path.as_str();
    if p.starts_with("/kv/") {
        match req.method.as_str() {
            "GET" => "kv_get",
            "PUT" => "kv_put",
            "DELETE" => "kv_delete",
            _ => "kv_other",
        }
    } else if p.starts_with("/ring/") {
        "ring"
    } else if p == "/nodes" {
        "nodes"
    } else if p == "/metrics" {
        "metrics"
    } else if p.starts_with("/admin/") {
        "admin"
    } else {
        "other"
    }
}

/// The client's `X-Request-Id`, if it is 1 to 64 visible ASCII characters
/// (anything else could break a log line or flood the logs).
fn request_id(req: &Request) -> Option<String> {
    let v = req.header("x-request-id")?;
    (!v.is_empty() && v.len() <= 64 && v.bytes().all(|b| b.is_ascii_graphic()))
        .then(|| v.to_string())
}

fn wall_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map_or(0, |d| d.as_millis() as u64)
}

fn rebalance_json(r: &RebalanceReport) -> String {
    let counts = |m: &BTreeMap<String, usize>| {
        m.iter()
            .map(|(k, v)| format!("{}:{v}", json_string(k)))
            .collect::<Vec<_>>()
            .join(",")
    };
    format!(
        "{{\"node\":{},\"keys_streamed\":{},\"keys_dropped\":{},\"before\":{{{}}},\"after\":{{{}}}}}",
        json_string(&r.node),
        r.keys_streamed,
        r.keys_dropped,
        counts(&r.before),
        counts(&r.after)
    )
}

impl KvService {
    /// Serve `cluster`.
    pub fn new(cluster: Cluster) -> Self {
        KvService {
            cluster: Mutex::new(cluster),
            metrics: ServiceMetrics::new(),
            next_request: AtomicU64::new(0),
            logs: LogBuffer::new(LOG_LINES_KEPT),
            log_to_stderr: AtomicBool::new(false),
        }
    }

    /// The cluster, for tests that want to look inside or inject failures
    /// directly.
    pub fn cluster(&self) -> MutexGuard<'_, Cluster> {
        // No request should be able to panic in here. If one does anyway,
        // the others go on: every replica's state stands on its own, and
        // read repair and anti-entropy fix a write that got only halfway.
        self.cluster.lock().unwrap_or_else(|p| p.into_inner())
    }

    /// The service's metrics.
    pub fn metrics(&self) -> &ServiceMetrics {
        &self.metrics
    }

    /// Also write every log line to standard error (the `kvserver` binary
    /// turns this on; tests read [`KvService::recent_logs`] instead).
    pub fn log_to_stderr(&self, on: bool) {
        self.log_to_stderr.store(on, Ordering::Relaxed);
    }

    /// The last [`LOG_LINES_KEPT`] structured log lines, oldest first.
    pub fn recent_logs(&self) -> Vec<String> {
        self.logs.lines()
    }

    fn log(&self, line: String) {
        if self.log_to_stderr.load(Ordering::Relaxed) {
            eprintln!("{line}");
        }
        self.logs.push(line);
    }

    /// This service as an HTTP handler for [`crate::http::Server`]: adds the
    /// `X-Request-Id` header and writes one structured log line per request.
    pub fn handler(self: Arc<Self>) -> Handler {
        Arc::new(move |req: &Request| self.handle_logged(req))
    }

    /// [`KvService::handle`] plus the request id and the log line (what the
    /// HTTP handler runs).
    pub fn handle_logged(&self, req: &Request) -> Response {
        let rid = request_id(req).unwrap_or_else(|| {
            format!(
                "req-{}",
                self.next_request.fetch_add(1, Ordering::Relaxed) + 1
            )
        });
        let started = Instant::now();
        let resp = self.handle(req);
        let level = match resp.status {
            500.. => "error",
            400.. => "warn",
            _ => "info",
        };
        let mut line = LogLine::new(wall_ms(), level, "request")
            .str("request_id", &rid)
            .str("method", &req.method)
            .str("path", &req.path)
            .num("status", resp.status as u64)
            .num("duration_us", started.elapsed().as_micros() as u64);
        if let Some(c) = req.param("consistency") {
            line = line.str("consistency", c);
        }
        if resp.status >= 400 {
            line = line.str("error", &resp.body);
        }
        self.log(line.finish());
        resp.with_header("X-Request-Id", &rid)
    }

    /// Route one request and record its metrics (no sockets needed, so it
    /// is unit-testable).
    pub fn handle(&self, req: &Request) -> Response {
        let started = Instant::now();
        let resp = self.route(req);
        self.metrics
            .requests
            .add(&[endpoint(req), &resp.status.to_string()], 1);
        self.metrics
            .latency_us
            .observe(started.elapsed().as_micros() as u64);
        resp
    }

    fn route(&self, req: &Request) -> Response {
        let path = req.path.as_str();
        if let Some(key) = path.strip_prefix("/kv/") {
            let level = match req.param("consistency") {
                None => None,
                Some(c) => match Consistency::parse(c) {
                    Some(l) => Some(l),
                    None => return Response::error(400, "consistency must be one, quorum or all"),
                },
            };
            let (op, resp) = match req.method.as_str() {
                "GET" => ("get", self.read(key, level)),
                "PUT" => {
                    // Values are strings here. Replacing bad bytes would
                    // store something the client never sent.
                    let resp = match std::str::from_utf8(&req.body) {
                        Ok(v) => self.write(req, key, Some(v), level),
                        Err(_) => Response::error(400, "the value must be valid UTF-8"),
                    };
                    ("put", resp)
                }
                "DELETE" => ("delete", self.write(req, key, None, level)),
                _ => {
                    return Response::error(405, "use GET, PUT or DELETE")
                        .with_header("Allow", "GET, PUT, DELETE")
                }
            };
            let lvl = level.map_or("default", Consistency::name);
            self.metrics
                .operations
                .add(&[op, lvl, outcome(resp.status)], 1);
            return resp;
        }
        if let Some(key) = path.strip_prefix("/ring/") {
            if req.method != "GET" {
                return Response::error(405, "use GET").with_header("Allow", "GET");
            }
            let prefs = self.cluster().preference_list(key);
            return Response::json(
                200,
                format!(
                    "{{\"key\":{},\"point\":\"{}\",\"preference_list\":{}}}",
                    json_string(key),
                    Ring::key_point(key),
                    list(&prefs)
                ),
            );
        }
        if path == "/nodes" || path == "/metrics" {
            if req.method != "GET" {
                return Response::error(405, "use GET").with_header("Allow", "GET");
            }
            return if path == "/nodes" {
                self.nodes()
            } else {
                Response::text(
                    200,
                    "text/plain; version=0.0.4; charset=utf-8",
                    self.render_metrics(),
                )
            };
        }
        if let Some(action) = path.strip_prefix("/admin/") {
            if req.method != "POST" {
                return Response::error(405, "use POST").with_header("Allow", "POST");
            }
            return self.admin(req, action);
        }
        Response::error(404, "no such endpoint")
    }

    fn read(&self, key: &str, level: Option<Consistency>) -> Response {
        let result = {
            let mut c = self.cluster();
            match level {
                Some(l) => c.get_at(key, l),
                None => c.get(key),
            }
        };
        let report: ReadReport = match result {
            Ok(r) => r,
            Err(e) => {
                if let KvError::Quorum { op, .. } = e {
                    self.metrics.quorum_failures.add(&[op], 1);
                }
                return error_response(&e);
            }
        };
        self.metrics.read_repairs.add(report.repaired.len() as u64);
        if report.has_siblings() {
            self.metrics.sibling_reads.inc();
        }
        let values: Vec<String> = report
            .versions
            .iter()
            .map(|v| {
                v.value
                    .as_deref()
                    .map_or_else(|| "null".to_string(), json_string)
            })
            .collect();
        let ctx = report.context.to_string();
        let status = if report.found() { 200 } else { 404 };
        Response::json(
            status,
            format!(
                "{{\"key\":{},\"values\":[{}],\"context\":{},\"answered_by\":{},\"repaired\":{}}}",
                json_string(key),
                values.join(","),
                json_string(&ctx),
                list(&report.answered_by),
                list(&report.repaired)
            ),
        )
        .with_header("X-Context", &ctx)
    }

    fn write(
        &self,
        req: &Request,
        key: &str,
        value: Option<&str>,
        level: Option<Consistency>,
    ) -> Response {
        let context = match VClock::parse(req.header("x-context").unwrap_or("")) {
            Ok(c) => c,
            Err(e) => return Response::error(400, &e.to_string()),
        };
        let mut cluster = self.cluster();
        let result = match (req.param("coordinator"), value, level) {
            (Some(c), Some(v), None) => cluster.put_via(c, key, v, &context),
            (Some(c), Some(v), Some(l)) => cluster.put_via_at(c, key, v, &context, l),
            (None, Some(v), None) => cluster.put(key, v, &context),
            (None, Some(v), Some(l)) => cluster.put_at(key, v, &context, l),
            (Some(c), None, None) => cluster.delete_via(c, key, &context),
            (Some(c), None, Some(l)) => cluster.delete_via_at(c, key, &context, l),
            (None, None, None) => cluster.delete(key, &context),
            (None, None, Some(l)) => cluster.delete_at(key, &context, l),
        };
        drop(cluster);
        let report: WriteReport = match result {
            Ok(r) => r,
            Err(e) => {
                if let KvError::Quorum { op, .. } = e {
                    self.metrics.quorum_failures.add(&[op], 1);
                }
                return error_response(&e);
            }
        };
        self.metrics.hinted_writes.add(report.hinted.len() as u64);
        let hinted: Vec<String> = report
            .hinted
            .iter()
            .map(|(holder, to)| {
                format!(
                    "{{\"holder\":{},\"for\":{}}}",
                    json_string(holder),
                    json_string(to)
                )
            })
            .collect();
        let ctx = report.clock.to_string();
        Response::json(
            200,
            format!(
                "{{\"key\":{},\"context\":{},\"coordinator\":{},\"acks\":{},\"written\":{},\"hinted\":[{}]}}",
                json_string(key),
                json_string(&ctx),
                json_string(&report.coordinator),
                report.acks,
                list(&report.written),
                hinted.join(",")
            ),
        )
        .with_header("X-Context", &ctx)
    }

    fn nodes(&self) -> Response {
        let cluster = self.cluster();
        let nodes: Vec<String> = cluster
            .nodes()
            .map(|n| {
                let e = n.engine();
                format!(
                    "{{\"name\":{},\"up\":{},\"keys\":{},\"hints\":{},\"sstables\":{},\"wal_bytes\":{},\"write_amplification\":{:.2}}}",
                    json_string(n.name()),
                    n.is_up(),
                    n.len(),
                    n.hints().len(),
                    e.table_count(),
                    e.wal_bytes(),
                    e.stats().write_amplification()
                )
            })
            .collect();
        let c = cluster.config();
        Response::json(
            200,
            format!(
                "{{\"n\":{},\"r\":{},\"w\":{},\"compaction\":{},\"nodes\":[{}]}}",
                c.n,
                c.r,
                c.w,
                json_string(c.storage.compaction.name()),
                nodes.join(",")
            ),
        )
    }

    /// The metrics in the Prometheus text exposition format.
    pub fn render_metrics(&self) -> String {
        let m = &self.metrics;
        let mut out = String::new();
        m.requests.render_into(
            &mut out,
            "kv_requests_total",
            "HTTP requests by endpoint and status.",
        );
        m.operations.render_into(
            &mut out,
            "kv_operations_total",
            "Key operations by op, consistency level and outcome.",
        );
        m.quorum_failures.render_into(
            &mut out,
            "kv_quorum_failures_total",
            "Reads or writes that did not reach R or W replicas.",
        );
        render_scalar(
            &mut out,
            "kv_hinted_writes_total",
            "Write copies kept as hints for a down replica.",
            "counter",
            m.hinted_writes.get() as i64,
        );
        render_scalar(
            &mut out,
            "kv_read_repairs_total",
            "Replicas fixed by read repair.",
            "counter",
            m.read_repairs.get() as i64,
        );
        render_scalar(
            &mut out,
            "kv_sibling_reads_total",
            "Reads that returned concurrent versions.",
            "counter",
            m.sibling_reads.get() as i64,
        );
        m.latency_us.render(
            &mut out,
            "kv_request_duration_seconds",
            "Request latency at the front end.",
            1e6,
        );
        let cluster = self.cluster();
        let per = |f: &dyn Fn(&crate::node::Node) -> f64| -> Vec<(String, f64)> {
            cluster
                .nodes()
                .map(|n| (n.name().to_string(), f(n)))
                .collect()
        };
        render_gauge_family(
            &mut out,
            "kv_node_up",
            "1 if the node is up.",
            "node",
            &per(&|n| f64::from(u8::from(n.is_up()))),
        );
        render_gauge_family(
            &mut out,
            "kv_node_keys",
            "Keys held (tombstones included).",
            "node",
            &per(&|n| n.len() as f64),
        );
        render_gauge_family(
            &mut out,
            "kv_node_hints",
            "Hints waiting for delivery.",
            "node",
            &per(&|n| n.hints().len() as f64),
        );
        render_gauge_family(
            &mut out,
            "kv_node_sstables",
            "SSTables in the storage engine.",
            "node",
            &per(&|n| n.engine().table_count() as f64),
        );
        render_gauge_family(
            &mut out,
            "kv_node_wal_bytes",
            "Bytes in the write-ahead log.",
            "node",
            &per(&|n| n.engine().wal_bytes() as f64),
        );
        render_gauge_family(
            &mut out,
            "kv_node_write_amplification",
            "Bytes written to disk per byte written by users.",
            "node",
            &per(&|n| (n.engine().stats().write_amplification() * 100.0).round() / 100.0),
        );
        render_gauge_family(
            &mut out,
            "kv_node_tombstones_purged",
            "Tombstones dropped by compaction after the grace period.",
            "node",
            &per(&|n| n.engine().stats().tombstones_purged as f64),
        );
        out
    }

    fn admin(&self, req: &Request, action: &str) -> Response {
        let Ok(keep_unsynced) = req.param("keep_unsynced").unwrap_or("0").parse::<usize>() else {
            return Response::error(400, "keep_unsynced must be a non-negative integer");
        };
        let mut cluster = self.cluster();
        let node_op = |cluster: &mut Cluster, name: &str, op: &str| -> Result<(), KvError> {
            match op {
                "fail" => cluster.fail(name),
                "recover" => cluster.recover(name),
                "crash" => cluster.crash(name, keep_unsynced),
                _ => cluster.wipe(name),
            }
        };
        match action.split_once('/') {
            Some((op @ ("fail" | "recover" | "wipe" | "crash"), name)) => {
                let was_crashed = cluster.node(name).is_some_and(|n| n.crashed());
                match node_op(&mut cluster, name, op) {
                    Ok(()) => {
                        let node = cluster.node(name).expect("the op checked the name");
                        let mut body =
                            format!("{{\"node\":{},\"up\":{}", json_string(name), node.is_up());
                        if op == "recover" && was_crashed {
                            if let Some(r) = node.last_recovery() {
                                body.push_str(&format!(
                                    ",\"wal_replayed\":{},\"wal_dropped_bytes\":{},\"wal_damage\":{}",
                                    r.replayed,
                                    r.dropped_bytes,
                                    r.damage.map_or("null".into(), |d| json_string(d.name()))
                                ));
                            }
                        }
                        body.push('}');
                        Response::json(200, body)
                    }
                    Err(e) => error_response(&e),
                }
            }
            Some(("add-node", name)) => match cluster.add_node(name) {
                Ok(r) => Response::json(200, rebalance_json(&r)),
                Err(e) => error_response(&e),
            },
            Some(("remove-node", name)) => match cluster.remove_node(name) {
                Ok(r) => Response::json(200, rebalance_json(&r)),
                Err(e) => error_response(&e),
            },
            None if action == "handoff" => {
                let d: Vec<String> = cluster
                    .handoff()
                    .iter()
                    .map(|d| {
                        format!(
                            "{{\"from\":{},\"to\":{},\"key\":{}}}",
                            json_string(&d.from),
                            json_string(&d.to),
                            json_string(&d.key)
                        )
                    })
                    .collect();
                Response::json(200, format!("{{\"delivered\":[{}]}}", d.join(",")))
            }
            None if action == "anti-entropy" => {
                let x: Vec<String> = cluster
                    .anti_entropy_all()
                    .iter()
                    .map(|r| {
                        format!(
                            "{{\"a\":{},\"b\":{},\"shared_keys\":{},\"hashes_compared\":{},\"differing_leaves\":{},\"repaired_keys\":{}}}",
                            json_string(&r.a),
                            json_string(&r.b),
                            r.shared_keys,
                            r.hashes_compared,
                            r.differing_leaves,
                            list(&r.repaired_keys)
                        )
                    })
                    .collect();
                Response::json(200, format!("{{\"exchanges\":[{}]}}", x.join(",")))
            }
            None if action == "compact" => {
                cluster.compact_all();
                let tables: Vec<String> = cluster
                    .nodes()
                    .map(|n| {
                        format!(
                            "{}:{{\"sstables\":{},\"tombstones_purged\":{}}}",
                            json_string(n.name()),
                            n.engine().table_count(),
                            n.engine().stats().tombstones_purged
                        )
                    })
                    .collect();
                Response::json(200, format!("{{\"nodes\":{{{}}}}}", tables.join(",")))
            }
            None if action == "advance" => match req.param("ms").and_then(|v| v.parse().ok()) {
                Some(ms) if cluster.now().checked_add(ms).is_none() => {
                    Response::error(400, "ms would move the clock past its end")
                }
                Some(ms) => {
                    cluster.advance(ms);
                    Response::json(200, format!("{{\"now_ms\":{}}}", cluster.now()))
                }
                None => Response::error(400, "ms must be a non-negative integer"),
            },
            None if action == "quorum" => {
                let parse = |name: &str, current: usize| match req.param(name) {
                    None => Some(current),
                    Some(v) => v.parse().ok(),
                };
                let (r, w) = (
                    parse("r", cluster.config().r),
                    parse("w", cluster.config().w),
                );
                let (Some(r), Some(w)) = (r, w) else {
                    return Response::error(400, "r and w must be integers");
                };
                match cluster.set_quorum(r, w) {
                    Ok(()) => Response::json(
                        200,
                        format!("{{\"n\":{},\"r\":{r},\"w\":{w}}}", cluster.config().n),
                    ),
                    Err(e) => error_response(&e),
                }
            }
            _ => Response::error(404, "no such admin action"),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::cluster::Config;

    fn req(method: &str, target: &str, headers: &[(&str, &str)], body: &str) -> Request {
        let (path, query) = target.split_once('?').unwrap_or((target, ""));
        Request {
            method: method.into(),
            path: path.into(),
            query: query
                .split('&')
                .filter(|p| !p.is_empty())
                .map(|p| {
                    let (k, v) = p.split_once('=').unwrap_or((p, ""));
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

    fn service() -> KvService {
        KvService::new(Cluster::new(Config::default(), &["a", "b", "c", "d", "e"]).unwrap())
    }

    fn ctx_of(r: &Response) -> String {
        r.headers
            .iter()
            .find(|(k, _)| k == "X-Context")
            .map(|(_, v)| v.clone())
            .unwrap()
    }

    #[test]
    fn put_then_get_then_update_with_context() {
        let s = service();
        let put = s.handle(&req("PUT", "/kv/user:1", &[], "Ada"));
        assert_eq!(put.status, 200, "{}", put.body);
        let get = s.handle(&req("GET", "/kv/user:1", &[], ""));
        assert_eq!(get.status, 200);
        assert!(get.body.contains("\"values\":[\"Ada\"]"), "{}", get.body);
        let ctx = ctx_of(&get);
        assert_eq!(ctx, ctx_of(&put));
        let upd = s.handle(&req("PUT", "/kv/user:1", &[("X-Context", &ctx)], "Ada L."));
        assert_eq!(upd.status, 200);
        assert!(s
            .handle(&req("GET", "/kv/user:1", &[], ""))
            .body
            .contains("[\"Ada L.\"]"));
    }

    #[test]
    fn delete_makes_the_key_404_but_keeps_a_context() {
        let s = service();
        let ctx = ctx_of(&s.handle(&req("PUT", "/kv/k", &[], "v")));
        assert_eq!(
            s.handle(&req("DELETE", "/kv/k", &[("X-Context", &ctx)], ""))
                .status,
            200
        );
        let g = s.handle(&req("GET", "/kv/k", &[], ""));
        assert_eq!(g.status, 404);
        assert!(g.body.contains("\"values\":[null]"), "{}", g.body);
        assert_eq!(s.handle(&req("GET", "/kv/never", &[], "")).status, 404);
    }

    #[test]
    fn errors_map_to_status_codes() {
        let s = service();
        assert_eq!(
            s.handle(&req("PUT", "/kv/k", &[("X-Context", "a:x")], "v"))
                .status,
            400
        );
        assert_eq!(s.handle(&req("PUT", "/kv/", &[], "v")).status, 400);
        assert_eq!(s.handle(&req("POST", "/kv/k", &[], "v")).status, 405);
        assert_eq!(s.handle(&req("GET", "/admin/handoff", &[], "")).status, 405);
        assert_eq!(s.handle(&req("POST", "/nodes", &[], "")).status, 405);
        assert_eq!(s.handle(&req("POST", "/ring/k", &[], "")).status, 405);
        assert_eq!(s.handle(&req("GET", "/nope", &[], "")).status, 404);
        assert_eq!(
            s.handle(&req("POST", "/admin/fail/zz", &[], "")).status,
            404
        );
        assert_eq!(s.handle(&req("POST", "/admin/reboot", &[], "")).status, 404);
        assert_eq!(
            s.handle(&req("POST", "/admin/quorum?r=9", &[], "")).status,
            400
        );
        assert_eq!(
            s.handle(&req("POST", "/admin/quorum?r=x", &[], "")).status,
            400
        );
        let prefs = s.cluster().preference_list("k");
        let outsider = ["a", "b", "c", "d", "e"]
            .into_iter()
            .find(|n| !prefs.contains(&n.to_string()))
            .unwrap();
        assert_eq!(
            s.handle(&req(
                "PUT",
                &format!("/kv/k?coordinator={outsider}"),
                &[],
                "v"
            ))
            .status,
            400
        );
        for p in &prefs {
            assert_eq!(
                s.handle(&req("POST", &format!("/admin/fail/{p}"), &[], ""))
                    .status,
                200
            );
        }
        let r = s.handle(&req("GET", "/kv/k", &[], ""));
        assert_eq!(r.status, 503);
        assert!(r.body.contains("\"needed\":2,\"got\":0"), "{}", r.body);
        assert_eq!(
            s.handle(&req(
                "PUT",
                &format!("/kv/k?coordinator={}", prefs[0]),
                &[],
                "v"
            ))
            .status,
            503
        );
    }

    #[test]
    fn ring_nodes_and_admin_endpoints() {
        let s = service();
        let ring = s.handle(&req("GET", "/ring/user:1", &[], ""));
        assert!(ring
            .body
            .contains(&format!("\"point\":\"{}\"", Ring::key_point("user:1"))));
        s.handle(&req("PUT", "/kv/x", &[], "1"));
        let nodes = s.handle(&req("GET", "/nodes", &[], ""));
        assert!(
            nodes.body.starts_with("{\"n\":3,\"r\":2,\"w\":2,"),
            "{}",
            nodes.body
        );
        assert!(
            nodes.body.contains("\"compaction\":\"size-tiered\""),
            "{}",
            nodes.body
        );
        assert_eq!(
            s.handle(&req("POST", "/admin/quorum?r=1&w=3", &[], ""))
                .body,
            "{\"n\":3,\"r\":1,\"w\":3}"
        );
        assert_eq!(
            s.handle(&req("POST", "/admin/wipe/a", &[], "")).body,
            "{\"node\":\"a\",\"up\":true}"
        );
        assert!(s
            .handle(&req("POST", "/admin/anti-entropy", &[], ""))
            .body
            .starts_with("{\"exchanges\":["));
        assert_eq!(
            s.handle(&req("POST", "/admin/handoff", &[], "")).body,
            "{\"delivered\":[]}"
        );
    }

    #[test]
    fn consistency_level_per_request() {
        let s = service();
        let prefs = s.cluster().preference_list("k");
        assert_eq!(
            s.handle(&req("PUT", "/kv/k?consistency=all", &[], "v"))
                .status,
            200
        );
        assert_eq!(
            s.handle(&req("GET", "/kv/k?consistency=bogus", &[], ""))
                .status,
            400
        );
        s.handle(&req("POST", &format!("/admin/fail/{}", prefs[2]), &[], ""));
        // ALL cannot be met with one replica down; ONE and QUORUM can.
        let all = s.handle(&req("GET", "/kv/k?consistency=all", &[], ""));
        assert_eq!(all.status, 503);
        assert!(all.body.contains("\"needed\":3,\"got\":2"), "{}", all.body);
        assert_eq!(
            s.handle(&req("GET", "/kv/k?consistency=ONE", &[], ""))
                .status,
            200
        );
        assert_eq!(
            s.handle(&req("GET", "/kv/k?consistency=quorum", &[], ""))
                .status,
            200
        );
        // A write at ALL still succeeds: the stand-in's hint counts (sloppy quorum).
        let put = s.handle(&req("PUT", "/kv/k?consistency=all", &[], "v2"));
        assert_eq!(put.status, 200, "{}", put.body);
        assert!(put.body.contains("\"hinted\":[{"), "{}", put.body);
        let m = s.metrics();
        assert_eq!(m.operations.get(&["get", "all", "unavailable"]), 1);
        assert_eq!(m.operations.get(&["put", "all", "ok"]), 2);
        assert_eq!(m.quorum_failures.get(&["read"]), 1);
        assert_eq!(m.hinted_writes.get(), 1);
    }

    #[test]
    fn metrics_endpoint_renders_prometheus_text() {
        let s = service();
        s.handle(&req("PUT", "/kv/a", &[], "1"));
        s.handle(&req("GET", "/kv/a", &[], ""));
        s.handle(&req("GET", "/nope", &[], ""));
        let r = s.handle(&req("GET", "/metrics", &[], ""));
        assert_eq!(r.status, 200);
        assert!(r.headers[0].1.starts_with("text/plain"));
        for line in [
            "kv_requests_total{endpoint=\"kv_put\",status=\"200\"} 1\n",
            "kv_requests_total{endpoint=\"other\",status=\"404\"} 1\n",
            "kv_operations_total{op=\"get\",consistency=\"default\",outcome=\"ok\"} 1\n",
            "kv_request_duration_seconds_count 3\n",
            "kv_node_up{node=\"a\"} 1\n",
            "# TYPE kv_node_write_amplification gauge\n",
        ] {
            assert!(r.body.contains(line), "missing {line:?} in\n{}", r.body);
        }
    }

    #[test]
    fn logged_handler_adds_a_request_id_and_one_json_line() {
        let s = service();
        let r = s.handle_logged(&req(
            "GET",
            "/kv/x?consistency=one",
            &[("X-Request-Id", "abc-1")],
            "",
        ));
        assert!(r
            .headers
            .contains(&("X-Request-Id".to_string(), "abc-1".to_string())));
        let r2 = s.handle_logged(&req("GET", "/nodes", &[("X-Request-Id", "bad id")], ""));
        assert!(r2
            .headers
            .contains(&("X-Request-Id".to_string(), "req-1".to_string())));
        let logs = s.recent_logs();
        assert_eq!(logs.len(), 2);
        assert!(logs[0].contains("\"request_id\":\"abc-1\""), "{}", logs[0]);
        assert!(
            logs[0].contains("\"level\":\"warn\",\"msg\":\"request\""),
            "404 is a warning: {}",
            logs[0]
        );
        assert!(logs[0].contains("\"consistency\":\"one\""));
        assert!(logs[1].contains("\"status\":200"));
    }

    #[test]
    fn crash_recover_rebalance_compact_and_advance_endpoints() {
        let s = service();
        s.handle(&req("PUT", "/kv/k", &[], "v"));
        let owner = s.cluster().preference_list("k")[0].clone();
        assert_eq!(
            s.handle(&req("POST", &format!("/admin/crash/{owner}"), &[], ""))
                .body,
            format!("{{\"node\":\"{owner}\",\"up\":false}}")
        );
        let rec = s.handle(&req("POST", &format!("/admin/recover/{owner}"), &[], ""));
        assert!(
            rec.body
                .contains("\"wal_replayed\":1,\"wal_dropped_bytes\":0,\"wal_damage\":null"),
            "{}",
            rec.body
        );
        let add = s.handle(&req("POST", "/admin/add-node/f", &[], ""));
        assert_eq!(add.status, 200, "{}", add.body);
        assert!(
            add.body.starts_with("{\"node\":\"f\",\"keys_streamed\":"),
            "{}",
            add.body
        );
        assert_eq!(
            s.handle(&req("POST", "/admin/add-node/f", &[], "")).status,
            400
        );
        assert_eq!(
            s.handle(&req("POST", "/admin/remove-node/f", &[], ""))
                .status,
            200
        );
        assert_eq!(
            s.handle(&req("POST", "/admin/remove-node/zz", &[], ""))
                .status,
            404
        );
        assert!(s
            .handle(&req("POST", "/admin/compact", &[], ""))
            .body
            .starts_with("{\"nodes\":{\"a\":"));
        assert_eq!(
            s.handle(&req("POST", "/admin/advance?ms=5", &[], "")).body,
            "{\"now_ms\":5}"
        );
        assert_eq!(
            s.handle(&req("POST", "/admin/advance?ms=x", &[], ""))
                .status,
            400
        );
        assert_eq!(s.handle(&req("GET", "/kv/k", &[], "")).status, 200);
        // Numbers that do not fit are refused before anything happens.
        for target in [
            "/admin/advance?ms=18446744073709551615".to_string(),
            "/admin/advance?ms=-1".to_string(),
            format!("/admin/crash/{owner}?keep_unsynced=lots"),
        ] {
            assert_eq!(s.handle(&req("POST", &target, &[], "")).status, 400);
        }
        assert_eq!(s.cluster().now(), 5);
        assert!(s.cluster().node(&owner).unwrap().is_up());
    }

    /// `?coordinator=` works for a delete as it does for a put.
    #[test]
    fn delete_goes_through_the_chosen_coordinator() {
        let s = service();
        s.handle(&req("PUT", "/kv/k", &[], "v"));
        let second = s.cluster().preference_list("k")[1].clone();
        for level in ["", "&consistency=one"] {
            let target = format!("/kv/k?coordinator={second}{level}");
            let del = s.handle(&req("DELETE", &target, &[], ""));
            assert_eq!(del.status, 200, "{}", del.body);
            assert!(
                del.body.contains(&format!("\"coordinator\":\"{second}\"")),
                "{}",
                del.body
            );
        }
        assert_eq!(s.handle(&req("GET", "/kv/k", &[], "")).status, 404);
        let target = "/kv/k?coordinator=nobody";
        assert_eq!(s.handle(&req("DELETE", target, &[], "")).status, 404);
    }
}
