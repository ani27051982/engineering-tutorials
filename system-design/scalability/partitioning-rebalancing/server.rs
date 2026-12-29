//! The partitioned key-value service over HTTP: a gateway that routes by
//! its cached routing table, direct node endpoints that answer `MOVED`, the
//! placement driver's admin API, and a background rebalancer that moves
//! partitions online, throttled, while requests keep coming.
//!
//! | Method and path | Answer |
//! |---|---|
//! | `GET /health` | `{"status":"ok"}` |
//! | `PUT /kv/{key}` (body = value) | `200 {"key","version","partition","node","redirects"}` through the gateway |
//! | `GET /kv/{key}` | `200 {"key","value","version",...}` or `404` |
//! | `GET` or `PUT /node/{n}/kv/{key}` with `X-Epoch: e` | the node itself: `200`/`404`; `421 MOVED` with `X-Leader` and `X-Epoch`; `503 TRY_AGAIN` (frozen) or `UNAVAILABLE` |
//! | `GET /routing` | the routing table (version, epoch and replicas per partition) |
//! | `GET /stats` | partitions, leaders, keys and bytes per node, and the skew |
//! | `GET /rebalance` | moves running (phase, bytes) and pending, totals, throttle |
//! | `POST /admin/nodes?id=5` | add a node (or bring back a dead or drained one, empty) and rebalance onto it |
//! | `POST /admin/decommission?node=2` | drain a node (its replicas move away) |
//! | `POST /admin/kill?node=2` | crash a node (detected after the failure timeout) |
//! | `POST /admin/throttle?bytes_per_s=N` | change the copy bandwidth cap (0 = unthrottled) |
//! | `GET /metrics` | Prometheus text |
//!
//! One mutex guards the cluster and the rebalancer; no request holds it
//! while sleeping. Every response carries an `X-Request-Id` and every
//! request writes one JSON log line with it, also one the HTTP layer
//! refuses. There is no login: the `/admin` endpoints must not be reachable
//! from outside.
//!
//! Author: Animesh Kumar Dubey

use crate::cluster::{node_name, Advance, Cluster, ClusterConfig, NodeId, NodeState, Op, Reply};
use crate::http::{json_string, Handler, Refusal, RefusalHandler, Request, Response};
use crate::metrics::{render_scalar, Histogram, LabeledCounter, LogBuffer, LogLine};
use crate::planner::{Pacer, RebalanceConfig, Rebalancer};
use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write as _;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

/// Settings for [`Service::new`].
#[derive(Debug, Clone)]
pub struct ServiceConfig {
    /// Starting nodes (ids `1..=nodes`).
    pub nodes: u32,
    /// The cluster.
    pub cluster: ClusterConfig,
    /// The rebalancer (chunk size, throttle, moves per node).
    pub rebalance: RebalanceConfig,
    /// Keys written before serving (`key:00000` ...).
    pub preload_keys: u64,
    /// Bytes of each preloaded value.
    pub preload_value_bytes: usize,
    /// Pause between freeze and flip (the placement driver's round trip).
    pub flip_delay_ms: u64,
    /// Heartbeat and failure-detection period.
    pub tick_ms: u64,
}

impl Default for ServiceConfig {
    fn default() -> Self {
        ServiceConfig {
            nodes: 4,
            cluster: ClusterConfig::default(),
            rebalance: RebalanceConfig {
                chunk_bytes: 16 * 1024,
                bytes_per_s: Some(1 << 20),
                ..RebalanceConfig::default()
            },
            preload_keys: 10_000,
            preload_value_bytes: 100,
            flip_delay_ms: 2,
            tick_ms: 100,
        }
    }
}

/// The service's metrics.
pub struct ServiceMetrics {
    /// HTTP requests by endpoint and status.
    pub requests: LabeledCounter,
    /// Key operations by op (`get`, `put`) and result (`ok`, `not_found`,
    /// `moved`, `try_again`, `unavailable`).
    pub kv: LabeledCounter,
    /// Redirects the gateway followed.
    pub redirects: AtomicU64,
    /// Request latency, microseconds.
    pub latency_us: Histogram,
}

struct State {
    cluster: Cluster,
    reb: Rebalancer,
    /// The gateway's cached view: (epoch, leader) per partition.
    cache: Vec<(u64, Option<NodeId>)>,
    flip_due: BTreeMap<u64, u64>,
    /// Migrations started and not yet seen to end.
    running: BTreeSet<u64>,
}

/// The service.
pub struct Service {
    state: Mutex<State>,
    cfg: ServiceConfig,
    started: Instant,
    metrics: ServiceMetrics,
    next_request: AtomicU64,
    logs: LogBuffer,
    log_to_stderr: AtomicBool,
    stop: AtomicBool,
}

/// Largest number of node ids the admin API accepts. Every node has its own
/// time series in `/metrics`, and removed nodes keep theirs.
pub const MAX_NODES: usize = 100;
/// Largest throttle accepted, 1 TiB/s (0 turns the throttle off).
pub const MAX_THROTTLE: u64 = 1 << 40;
/// Every node refreshes its view from the routing table this often (only
/// the unfenced flip needs it).
pub const NODE_REFRESH_MS: u64 = 5_000;
/// Lines kept by [`Service::recent_logs`].
pub const LOG_LINES_KEPT: usize = 1024;

const ENDPOINTS: [&str; 8] = [
    "health",
    "metrics",
    "routing",
    "kv",
    "node",
    "admin",
    "rebalance",
    "stats",
];

fn endpoint(path: &str) -> &'static str {
    let first = path.trim_matches('/').split('/').next().unwrap_or("");
    ENDPOINTS
        .iter()
        .find(|e| **e == first)
        .copied()
        .unwrap_or("other")
}

/// `s` cut to `max` characters for a log line.
fn short(s: &str, max: usize) -> String {
    s.chars().take(max).collect()
}

fn parse_node(s: &str) -> Option<NodeId> {
    s.strip_prefix('n').unwrap_or(s).parse().ok()
}

fn sane_id(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 64
        && s.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_' || b == b'.')
}

fn sane_key(s: &str) -> bool {
    !s.is_empty() && s.len() <= 256 && !s.chars().any(|c| c.is_control())
}

fn wall_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// How one key request ended, for the gateway and the logs.
struct KvOutcome {
    resp: Response,
    node: Option<NodeId>,
    partition: u32,
    redirects: u32,
}

impl Service {
    /// Build the service and preload its keys.
    pub fn new(cfg: ServiceConfig) -> Result<Self, String> {
        let nodes: Vec<NodeId> = (1..=cfg.nodes).collect();
        let mut cluster = Cluster::new(cfg.cluster.clone(), &nodes)?;
        let value = "x".repeat(cfg.preload_value_bytes);
        for k in 0..cfg.preload_keys {
            let key = format!("key:{k:05}");
            let p = cluster.partition_of(&key);
            let r = cluster.table().routes[p as usize].clone();
            cluster.handle(
                r.leader().unwrap(),
                &key,
                r.epoch,
                Op::Put {
                    size: (key.len() + value.len()) as u64,
                    value: value.clone(),
                },
            );
        }
        let cache = cluster
            .table()
            .routes
            .iter()
            .map(|r| (r.epoch, r.leader()))
            .collect();
        Ok(Service {
            state: Mutex::new(State {
                cluster,
                reb: Rebalancer::new(cfg.rebalance.clone()),
                cache,
                flip_due: BTreeMap::new(),
                running: BTreeSet::new(),
            }),
            cfg,
            started: Instant::now(),
            metrics: ServiceMetrics {
                requests: LabeledCounter::new(&["endpoint", "status"]),
                kv: LabeledCounter::new(&["op", "result"]),
                redirects: AtomicU64::new(0),
                latency_us: Histogram::latency_us(),
            },
            next_request: AtomicU64::new(1),
            logs: LogBuffer::new(LOG_LINES_KEPT),
            log_to_stderr: AtomicBool::new(false),
            stop: AtomicBool::new(false),
        })
    }

    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|p| p.into_inner())
    }

    fn now_us(&self) -> u64 {
        self.started.elapsed().as_micros() as u64
    }

    /// Also write every log line to stderr.
    pub fn log_to_stderr(&self, on: bool) {
        self.log_to_stderr.store(on, Ordering::Relaxed);
    }

    /// The last log lines.
    pub fn recent_logs(&self) -> Vec<String> {
        self.logs.lines()
    }

    /// The metrics.
    pub fn metrics(&self) -> &ServiceMetrics {
        &self.metrics
    }

    fn emit(&self, line: String) {
        if self.log_to_stderr.load(Ordering::Relaxed) {
            eprintln!("{line}");
        }
        self.logs.push(line);
    }

    /// Start the background thread: heartbeats and failure detection every
    /// `tick_ms`, and the rebalancer's copy, catch-up, freeze and flip
    /// steps, paced by its throttle. Stops when the service is dropped or
    /// [`Service::stop`] is called.
    pub fn spawn_background(self: &Arc<Self>) -> JoinHandle<()> {
        let me = self.clone();
        thread::spawn(move || {
            let mut next_tick = 0u64;
            let mut next_refresh = NODE_REFRESH_MS * 1000;
            while !me.stop.load(Ordering::Relaxed) {
                let now_us = me.now_us();
                // Written after the lock is released: a slow stderr must not
                // hold up requests.
                let mut lines = Vec::new();
                {
                    let mut st = me.lock();
                    if now_us >= next_tick {
                        next_tick = now_us + me.cfg.tick_ms * 1000;
                        let dead = st.cluster.tick(now_us / 1000);
                        if !dead.is_empty() {
                            let st = &mut *st;
                            let planned = st.reb.replan(&st.cluster, "node failed");
                            for n in dead {
                                lines.push(
                                    LogLine::new(wall_ms(), "warn", "node declared dead")
                                        .str("node", &node_name(n))
                                        .num("moves_planned", planned as u64)
                                        .finish(),
                                );
                            }
                        }
                    } else {
                        st.cluster.set_now(now_us / 1000);
                    }
                    if now_us >= next_refresh {
                        next_refresh = now_us + NODE_REFRESH_MS * 1000;
                        st.cluster.refresh_all_nodes();
                    }
                    me.rebalance_step(&mut st, now_us, &mut lines);
                }
                for l in lines {
                    me.emit(l);
                }
                thread::sleep(Duration::from_millis(1));
            }
        })
    }

    /// Ask the background thread to stop.
    pub fn stop(&self) {
        self.stop.store(true, Ordering::Relaxed);
    }

    fn rebalance_step(&self, st: &mut State, now_us: u64, lines: &mut Vec<String>) {
        let State {
            cluster,
            reb,
            flip_due,
            running,
            ..
        } = st;
        let (started, transfers) = reb.start_ready(cluster);
        for id in started {
            running.insert(id);
            let m = &cluster.migrations()[&id];
            lines.push(
                LogLine::new(wall_ms(), "info", "migration started")
                    .num("migration", id)
                    .num("partition", m.partition as u64)
                    .str("from", &m.from.map_or("-".into(), node_name))
                    .str("to", &node_name(m.to))
                    .str("reason", &m.reason)
                    .finish(),
            );
        }
        for a in transfers {
            lines.push(
                LogLine::new(wall_ms(), "info", "leader transfer")
                    .str("action", &a.describe())
                    .finish(),
            );
        }
        for id in cluster.active_migrations() {
            if let Some(&due) = flip_due.get(&id) {
                if now_us >= due {
                    flip_due.remove(&id);
                    if cluster.flip(id).is_ok() {
                        let m = &cluster.migrations()[&id];
                        lines.push(
                            LogLine::new(wall_ms(), "info", "migration flipped")
                                .num("migration", id)
                                .num("partition", m.partition as u64)
                                .str("to", &node_name(m.to))
                                .num("epoch", cluster.table().routes[m.partition as usize].epoch)
                                .num("bytes", m.bytes_copied + m.log_bytes)
                                .finish(),
                        );
                    }
                }
                continue;
            }
            let m = cluster.migrations()[&id].clone();
            let Some(src) = cluster.table().routes[m.partition as usize].leader() else {
                continue;
            };
            let nodes = [src, m.to];
            if nodes.iter().any(|&n| reb.pacer.free_at(n) > now_us) {
                continue;
            }
            match cluster.advance(id, reb.cfg.chunk_bytes) {
                Advance::Progress(b) => {
                    reb.pacer.reserve(&nodes, b, now_us);
                }
                Advance::ReadyToFlip(b) => {
                    reb.pacer.reserve(&nodes, b, now_us);
                    flip_due.insert(id, now_us + self.cfg.flip_delay_ms * 1000);
                }
                Advance::Idle => {}
            }
        }
        // Forget the moves that ended, and say why one was given up.
        let active = cluster.active_migrations();
        flip_due.retain(|id, _| active.contains(id));
        running.retain(|id| {
            if active.contains(id) {
                return true;
            }
            let m = cluster.migrations().get(id);
            if let Some((m, why)) = m.and_then(|m| Some((m, m.abort_reason.as_ref()?))) {
                lines.push(
                    LogLine::new(wall_ms(), "warn", "migration aborted")
                        .num("migration", *id)
                        .num("partition", m.partition as u64)
                        .str("to", &node_name(m.to))
                        .str("reason", why)
                        .finish(),
                );
            }
            false
        });
    }

    /// Run the rebalancer until it is idle (for tests and the load test),
    /// or until `timeout` passes. Returns true if idle.
    pub fn wait_idle(&self, timeout: Duration) -> bool {
        let t0 = Instant::now();
        while t0.elapsed() < timeout {
            {
                let st = self.lock();
                if st.reb.idle(&st.cluster) {
                    return true;
                }
            }
            thread::sleep(Duration::from_millis(5));
        }
        false
    }

    /// Wrap the service as an HTTP handler.
    pub fn handler(self: Arc<Self>) -> Handler {
        Arc::new(move |req: &Request| self.handle(req))
    }

    /// Answers for what the HTTP layer refuses: counted, logged and with an
    /// `X-Request-Id`, like every other request.
    pub fn refusal_handler(self: Arc<Self>) -> RefusalHandler {
        Arc::new(move |r: &Refusal| {
            let resp = Response::error(r.status, r.message);
            self.finish("-", "-", self.next_id(), Instant::now(), resp, None)
        })
    }

    fn next_id(&self) -> String {
        format!("req-{}", self.next_request.fetch_add(1, Ordering::Relaxed))
    }

    /// Serve one request: route it, then count, time and log it.
    pub fn handle(&self, req: &Request) -> Response {
        let t0 = Instant::now();
        let id = match req.header("x-request-id") {
            Some(v) if sane_id(v) => v.to_string(),
            _ => self.next_id(),
        };
        let (resp, at) = match self.route(req) {
            Ok(o) => (o.resp, Some((o.partition, o.node, o.redirects))),
            Err(r) => (r, None),
        };
        self.finish(&req.method, &req.path, id, t0, resp, at)
    }

    /// Count, time and log an answer, and give it its request id. `at` is
    /// the partition, node and redirects of a key request.
    fn finish(
        &self,
        method: &str,
        path: &str,
        id: String,
        t0: Instant,
        resp: Response,
        at: Option<(u32, Option<NodeId>, u32)>,
    ) -> Response {
        let resp = resp.with_header("X-Request-Id", &id);
        let us = t0.elapsed().as_micros() as u64;
        self.metrics.latency_us.observe(us);
        let status = resp.status.to_string();
        self.metrics.requests.add(&[endpoint(path), &status], 1);
        let level = match resp.status {
            421 | 503 => "warn",
            500.. => "error",
            _ => "info",
        };
        let mut line = LogLine::new(wall_ms(), level, "request")
            .str("request_id", &id)
            .str("method", &short(method, 16))
            .str("path", &short(path, 512))
            .num("status", resp.status as u64)
            .num("duration_us", us);
        if let Some((partition, node, redirects)) = at {
            line = line.num("partition", partition as u64);
            if let Some(n) = node {
                line = line
                    .str("node", &node_name(n))
                    .num("redirects", redirects as u64);
            }
        }
        self.emit(line.finish());
        resp
    }

    fn route(&self, req: &Request) -> Result<KvOutcome, Response> {
        let path = req.path.strip_prefix('/').unwrap_or(&req.path);
        let method = req.method.as_str();
        // The key is everything after the prefix, exactly as sent: "kv/a",
        // "a/" and "a" are three keys, here and at the node endpoint.
        let direct = path
            .strip_prefix("node/")
            .and_then(|rest| rest.split_once("/kv/"));
        let key = path.strip_prefix("kv/").or(direct.map(|(_, key)| key));
        if let Some(key) = key {
            if !matches!(method, "GET" | "PUT") {
                return Err(Response::error(405, "method not allowed"));
            }
            let Some((n, _)) = direct.filter(|_| !path.starts_with("kv/")) else {
                return self.gateway(method, key, req);
            };
            let n = parse_node(n).ok_or_else(|| Response::error(400, "bad node id"))?;
            let epoch = match req.header("x-epoch") {
                Some(e) => e.parse().map_err(|_| Response::error(400, "bad X-Epoch"))?,
                None => 0,
            };
            return self.direct(method, n, key, epoch, req);
        }
        let parts: Vec<&str> = path.trim_end_matches('/').splitn(3, '/').collect();
        let plain = |resp: Response| -> Result<KvOutcome, Response> { Err(resp) };
        match (method, parts.as_slice()) {
            ("GET", ["health"]) => plain(Response::json(200, "{\"status\":\"ok\"}".into())),
            ("GET", ["metrics"]) => plain(Response::text(
                200,
                "text/plain; version=0.0.4",
                self.render_metrics(),
            )),
            ("GET", ["routing"]) => plain(Response::json(200, self.routing_json())),
            ("GET", ["stats"]) => plain(Response::json(200, self.stats_json())),
            ("GET", ["rebalance"]) => plain(Response::json(200, self.rebalance_json())),
            ("POST", ["admin", what]) => plain(self.admin(what, req)),
            (_, ["health" | "metrics" | "routing" | "stats" | "rebalance"]) | (_, ["admin", _]) => {
                plain(Response::error(405, "method not allowed"))
            }
            _ => plain(Response::error(404, "not found")),
        }
    }

    fn op_for(method: &str, key: &str, req: &Request) -> Result<Op, Response> {
        if !sane_key(key) {
            return Err(Response::error(
                400,
                "key must be 1 to 256 bytes with no control characters",
            ));
        }
        if method == "PUT" {
            let value = String::from_utf8(req.body.clone())
                .map_err(|_| Response::error(400, "value must be UTF-8"))?;
            Ok(Op::Put {
                size: (key.len() + value.len()) as u64,
                value,
            })
        } else {
            Ok(Op::Get)
        }
    }

    fn count(&self, op: &Op, reply: &Reply) {
        let op = if matches!(op, Op::Put { .. }) {
            "put"
        } else {
            "get"
        };
        let result = match reply {
            Reply::Found(Some(_)) | Reply::Written { .. } => "ok",
            Reply::Found(None) => "not_found",
            Reply::Moved { .. } => "moved",
            Reply::TryAgain { .. } => "try_again",
            Reply::Unavailable { .. } => "unavailable",
        };
        self.metrics.kv.add(&[op, result], 1);
    }

    fn reply_response(
        key: &str,
        partition: u32,
        node: NodeId,
        reply: &Reply,
        redirects: u32,
    ) -> Response {
        match reply {
            Reply::Found(Some(e)) => Response::json(
                200,
                format!(
                    "{{\"key\":{},\"value\":{},\"version\":{},\"partition\":{partition},\"node\":\"{}\",\"redirects\":{redirects}}}",
                    json_string(key),
                    json_string(&e.value),
                    e.version,
                    node_name(node)
                ),
            ),
            Reply::Found(None) => Response::json(
                404,
                format!("{{\"error\":\"not found\",\"key\":{},\"partition\":{partition}}}", json_string(key)),
            ),
            Reply::Written { version } => Response::json(
                200,
                format!(
                    "{{\"key\":{},\"version\":{version},\"partition\":{partition},\"node\":\"{}\",\"redirects\":{redirects}}}",
                    json_string(key),
                    node_name(node)
                ),
            ),
            Reply::Moved { partition, leader, epoch } => {
                let l = leader.map_or("none".to_string(), node_name);
                Response::json(
                    421,
                    format!("{{\"error\":\"moved\",\"partition\":{partition},\"leader\":\"{l}\",\"epoch\":{epoch}}}"),
                )
                .with_header("X-Leader", &l)
                .with_header("X-Epoch", &epoch.to_string())
            }
            Reply::TryAgain { partition, reason } => Response::json(
                503,
                format!("{{\"error\":\"try_again\",\"partition\":{partition},\"reason\":{}}}", json_string(reason)),
            )
            .with_header("Retry-After", "0")
            .with_header("X-Retry-After-Ms", "2"),
            Reply::Unavailable { reason } => Response::json(
                503,
                format!("{{\"error\":\"unavailable\",\"partition\":{partition},\"reason\":{}}}", json_string(reason)),
            )
            .with_header("Retry-After", "1"),
        }
    }

    /// The node endpoint: no routing, no retries; the node answers for itself.
    fn direct(
        &self,
        method: &str,
        n: NodeId,
        key: &str,
        epoch: u64,
        req: &Request,
    ) -> Result<KvOutcome, Response> {
        let op = Self::op_for(method, key, req)?;
        let mut st = self.lock();
        let p = st.cluster.partition_of(key);
        let reply = st.cluster.handle(n, key, epoch, op.clone());
        drop(st);
        self.count(&op, &reply);
        Ok(KvOutcome {
            resp: Self::reply_response(key, p, n, &reply, 0),
            node: Some(n),
            partition: p,
            redirects: 0,
        })
    }

    /// The gateway: a smart client inside the service. It sends to the
    /// leader its cache names, follows `MOVED` (updating the cache entry),
    /// waits 2 ms on `TRY_AGAIN`, and refreshes its whole cache and waits
    /// 20 ms on `UNAVAILABLE`; at most 8 attempts.
    fn gateway(&self, method: &str, key: &str, req: &Request) -> Result<KvOutcome, Response> {
        let op = Self::op_for(method, key, req)?;
        let mut redirects = 0;
        let mut last = None;
        for _ in 0..8 {
            let mut st = self.lock();
            let p = st.cluster.partition_of(key);
            let (epoch, leader) = st.cache[p as usize];
            let Some(node) = leader else {
                return Ok(KvOutcome {
                    resp: Response::error(503, "partition has no replica"),
                    node: None,
                    partition: p,
                    redirects,
                });
            };
            let reply = st.cluster.handle(node, key, epoch, op.clone());
            self.count(&op, &reply);
            let wait = match &reply {
                Reply::Moved {
                    partition,
                    leader,
                    epoch,
                } => {
                    st.cache[*partition as usize] = (*epoch, *leader);
                    redirects += 1;
                    self.metrics.redirects.fetch_add(1, Ordering::Relaxed);
                    0
                }
                Reply::TryAgain { .. } => 2,
                Reply::Unavailable { .. } => {
                    let fresh: Vec<(u64, Option<NodeId>)> = st
                        .cluster
                        .table()
                        .routes
                        .iter()
                        .map(|r| (r.epoch, r.leader()))
                        .collect();
                    st.cache = fresh;
                    20
                }
                _ => {
                    return Ok(KvOutcome {
                        resp: Self::reply_response(key, p, node, &reply, redirects),
                        node: Some(node),
                        partition: p,
                        redirects,
                    })
                }
            };
            drop(st);
            last = Some((p, node, reply));
            if wait > 0 {
                thread::sleep(Duration::from_millis(wait));
            }
        }
        let (p, node, reply) = last.expect("at least one attempt");
        Ok(KvOutcome {
            resp: Self::reply_response(key, p, node, &reply, redirects),
            node: Some(node),
            partition: p,
            redirects,
        })
    }

    fn admin(&self, what: &str, req: &Request) -> Response {
        let node = |name: &str| -> Result<NodeId, Response> {
            let v = req
                .param(name)
                .ok_or_else(|| Response::error(400, &format!("missing {name}")))?;
            parse_node(v).ok_or_else(|| Response::error(400, &format!("bad {name}")))
        };
        let mut st = self.lock();
        let st = &mut *st;
        let r = match what {
            "nodes" => node("id").and_then(|n| {
                // A dead node, or a drained one, may come back under its old
                // id, as a new and empty process.
                let gone = |s: &NodeState| s.declared_dead || (s.draining && s.replicas.is_empty());
                match st.cluster.nodes().get(&n) {
                    Some(s) if !gone(s) => return Err(Response::error(409, "node exists")),
                    None if st.cluster.nodes().len() >= MAX_NODES => {
                        return Err(Response::error(409, "too many nodes"))
                    }
                    _ => st.cluster.add_node(n),
                }
                let planned = st.reb.replan(&st.cluster, "node added");
                Ok(format!(
                    "{{\"node\":\"{}\",\"moves_planned\":{planned}}}",
                    node_name(n)
                ))
            }),
            "decommission" => node("node").and_then(|n| {
                if !st.cluster.nodes().contains_key(&n) {
                    return Err(Response::error(404, "no such node"));
                }
                let left = st.cluster.live_nodes().iter().filter(|&&l| l != n).count();
                if left < st.cluster.config().replication {
                    return Err(Response::error(
                        409,
                        "the nodes left could not hold every replica: add one first",
                    ));
                }
                st.cluster.drain(n);
                let planned = st.reb.replan(&st.cluster, "node removed");
                Ok(format!(
                    "{{\"node\":\"{}\",\"draining\":true,\"moves_planned\":{planned}}}",
                    node_name(n)
                ))
            }),
            "kill" => node("node").and_then(|n| {
                if !st.cluster.nodes().contains_key(&n) {
                    return Err(Response::error(404, "no such node"));
                }
                st.cluster.kill(n);
                Ok(format!(
                    "{{\"node\":\"{}\",\"crashed\":true,\"declared_dead_after_ms\":{}}}",
                    node_name(n),
                    st.cluster.config().failure_timeout_ms
                ))
            }),
            "throttle" => match req.param("bytes_per_s").and_then(|v| v.parse::<u64>().ok()) {
                Some(b) if b <= MAX_THROTTLE => {
                    st.reb.pacer = Pacer::new(if b == 0 { None } else { Some(b) });
                    st.reb.cfg.bytes_per_s = st.reb.pacer.bytes_per_s;
                    Ok(format!("{{\"bytes_per_s\":{b}}}"))
                }
                _ => Err(Response::error(
                    400,
                    "bytes_per_s must be a number up to 2^40",
                )),
            },
            _ => Err(Response::error(404, "unknown admin action")),
        };
        match r {
            Ok(body) => Response::json(202, body),
            Err(e) => e,
        }
    }

    fn routing_json(&self) -> String {
        let st = self.lock();
        let t = st.cluster.table();
        let routes: Vec<String> = t
            .routes
            .iter()
            .enumerate()
            .map(|(p, r)| {
                let reps: Vec<String> = r
                    .replicas
                    .iter()
                    .map(|&n| format!("\"{}\"", node_name(n)))
                    .collect();
                format!(
                    "{{\"partition\":{p},\"epoch\":{},\"replicas\":[{}]}}",
                    r.epoch,
                    reps.join(",")
                )
            })
            .collect();
        format!(
            "{{\"version\":{},\"partitions\":{},\"routes\":[{}]}}",
            t.version,
            t.routes.len(),
            routes.join(",")
        )
    }

    fn stats_json(&self) -> String {
        let st = self.lock();
        let c = &st.cluster;
        let (held, usage) = (c.table_counts(), c.node_usage());
        let nodes: Vec<String> = c
            .nodes()
            .iter()
            .map(|(&n, s)| {
                let (keys, bytes) = usage[&n];
                format!(
                    "{{\"node\":\"{}\",\"up\":{},\"declared_dead\":{},\"draining\":{},\"replicas\":{},\"leaders\":{},\"keys\":{keys},\"bytes\":{bytes}}}",
                    node_name(n),
                    s.up,
                    s.declared_dead,
                    s.draining,
                    held[&n].0,
                    held[&n].1
                )
            })
            .collect();
        let skew = skew(&c.replica_counts());
        format!(
            "{{\"nodes\":[{}],\"replica_skew\":{skew:.3}}}",
            nodes.join(",")
        )
    }

    fn rebalance_json(&self) -> String {
        let st = self.lock();
        let c = &st.cluster;
        let active: Vec<String> = c
            .active_migrations()
            .iter()
            .map(|id| {
                let m = &c.migrations()[id];
                format!(
                    "{{\"id\":{id},\"partition\":{},\"from\":{},\"to\":\"{}\",\"phase\":\"{}\",\"bytes_copied\":{},\"reason\":{}}}",
                    m.partition,
                    m.from.map_or("null".to_string(), |f| format!("\"{}\"", node_name(f))),
                    node_name(m.to),
                    m.phase.as_str(),
                    m.bytes_copied + m.log_bytes,
                    json_string(&m.reason)
                )
            })
            .collect();
        let s = &c.stats;
        format!(
            "{{\"idle\":{},\"active\":[{}],\"pending\":{},\"moves_done\":{},\"moves_aborted\":{},\"bytes_moved\":{},\"leader_transfers\":{},\"promotions\":{},\"freeze_ms_max\":{},\"throttle_bytes_per_s\":{}}}",
            st.reb.idle(c),
            active.join(","),
            st.reb.pending.len(),
            s.moves_done,
            s.moves_aborted,
            s.bytes_moved,
            s.leader_transfers,
            s.promotions,
            s.freeze_ms_max,
            st.reb.cfg.bytes_per_s.map_or("null".to_string(), |b| b.to_string())
        )
    }

    /// `GET /metrics` in the Prometheus text format.
    pub fn render_metrics(&self) -> String {
        let mut out = String::new();
        {
            let st = self.lock();
            let c = &st.cluster;
            let (held, usage) = (c.table_counts(), c.node_usage());
            let gauge = |out: &mut String, name: &str, help: &str, f: &dyn Fn(NodeId) -> u64| {
                let _ = writeln!(out, "# HELP {name} {help}\n# TYPE {name} gauge");
                for &n in c.nodes().keys() {
                    let _ = writeln!(out, "{name}{{node=\"{}\"}} {}", node_name(n), f(n));
                }
            };
            gauge(
                &mut out,
                "pr_node_up",
                "0 once the placement driver has declared the node dead.",
                &|n| u64::from(!c.nodes()[&n].declared_dead),
            );
            gauge(
                &mut out,
                "pr_node_partitions",
                "Partition replicas on the node.",
                &|n| held[&n].0 as u64,
            );
            gauge(
                &mut out,
                "pr_node_leaders",
                "Partitions the node leads.",
                &|n| held[&n].1 as u64,
            );
            gauge(
                &mut out,
                "pr_node_keys",
                "Keys stored on the node (all replicas).",
                &|n| usage[&n].0,
            );
            gauge(
                &mut out,
                "pr_node_bytes",
                "Bytes stored on the node (all replicas).",
                &|n| usage[&n].1,
            );
            let _ = writeln!(
                out,
                "# HELP pr_replica_skew_ratio Most replicas on one node over the mean.\n# TYPE pr_replica_skew_ratio gauge\npr_replica_skew_ratio {:.3}",
                skew(&c.replica_counts())
            );
            let active = c.active_migrations();
            let mut by_phase: BTreeMap<&str, i64> = ["copying", "catching_up", "frozen"]
                .into_iter()
                .map(|p| (p, 0))
                .collect();
            for id in &active {
                *by_phase
                    .entry(c.migrations()[id].phase.as_str())
                    .or_insert(0) += 1;
            }
            let _ = writeln!(out, "# HELP pr_migrations_active Moves running, by phase.\n# TYPE pr_migrations_active gauge");
            for (p, v) in &by_phase {
                let _ = writeln!(out, "pr_migrations_active{{phase=\"{p}\"}} {v}");
            }
            let s = &c.stats;
            render_scalar(
                &mut out,
                "pr_migrations_pending",
                "Moves planned and not started.",
                "gauge",
                st.reb.pending.len() as i64,
            );
            render_scalar(
                &mut out,
                "pr_moves_total",
                "Partition replica moves flipped.",
                "counter",
                s.moves_done as i64,
            );
            render_scalar(
                &mut out,
                "pr_moves_aborted_total",
                "Moves aborted (a node died).",
                "counter",
                s.moves_aborted as i64,
            );
            render_scalar(
                &mut out,
                "pr_bytes_moved_total",
                "Bytes copied by moves.",
                "counter",
                s.bytes_moved as i64,
            );
            render_scalar(
                &mut out,
                "pr_leader_transfers_total",
                "Leadership transfers.",
                "counter",
                s.leader_transfers as i64,
            );
            render_scalar(
                &mut out,
                "pr_promotions_total",
                "Followers promoted after a leader died.",
                "counter",
                s.promotions as i64,
            );
            render_scalar(
                &mut out,
                "pr_partitions_lost_total",
                "Partitions left with no replica.",
                "counter",
                s.partitions_lost as i64,
            );
            render_scalar(
                &mut out,
                "pr_freeze_ms_max",
                "Longest write freeze of a flip.",
                "gauge",
                s.freeze_ms_max as i64,
            );
            render_scalar(
                &mut out,
                "pr_routing_version",
                "Routing table version.",
                "gauge",
                c.table().version as i64,
            );
            render_scalar(
                &mut out,
                "pr_rebalance_throttle_bytes_per_second",
                "Copy bandwidth cap per node (0 = unthrottled).",
                "gauge",
                st.reb.cfg.bytes_per_s.unwrap_or(0) as i64,
            );
        }
        self.metrics.kv.render_into(
            &mut out,
            "pr_kv_ops_total",
            "Key operations by op and result.",
        );
        render_scalar(
            &mut out,
            "pr_gateway_redirects_total",
            "MOVED answers the gateway followed.",
            "counter",
            self.metrics.redirects.load(Ordering::Relaxed) as i64,
        );
        self.metrics.requests.render_into(
            &mut out,
            "pr_http_requests_total",
            "HTTP requests by endpoint and status.",
        );
        self.metrics.latency_us.render(
            &mut out,
            "pr_request_duration_seconds",
            "Request latency.",
            1e6,
        );
        out
    }
}

impl Drop for Service {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
    }
}

/// Most replicas on one node over the mean (1.0 = perfectly even).
pub fn skew(counts: &BTreeMap<NodeId, usize>) -> f64 {
    let total: usize = counts.values().sum();
    if counts.is_empty() || total == 0 {
        return 1.0;
    }
    let mean = total as f64 / counts.len() as f64;
    *counts.values().max().unwrap() as f64 / mean
}

#[cfg(test)]
mod tests {
    use super::*;

    fn svc() -> Service {
        Service::new(ServiceConfig {
            preload_keys: 100,
            cluster: ClusterConfig {
                partitions: 16,
                ..ClusterConfig::default()
            },
            ..ServiceConfig::default()
        })
        .unwrap()
    }

    fn req(method: &str, path: &str, body: &str) -> Request {
        Request {
            method: method.into(),
            path: path.into(),
            query: Vec::new(),
            headers: Vec::new(),
            body: body.as_bytes().to_vec(),
        }
    }

    #[test]
    fn gateway_put_and_get() {
        let s = svc();
        let r = s.handle(&req("PUT", "/kv/hello", "world"));
        assert_eq!(r.status, 200, "{}", r.body);
        let r = s.handle(&req("GET", "/kv/hello", ""));
        assert!(r.body.contains("\"value\":\"world\""), "{}", r.body);
        assert_eq!(s.handle(&req("GET", "/kv/nope", "")).status, 404);
        assert_eq!(s.handle(&req("DELETE", "/kv/x", "")).status, 405);
        assert_eq!(s.handle(&req("GET", "/nothing", "")).status, 404);
    }

    #[test]
    fn a_node_that_does_not_lead_answers_421() {
        let s = svc();
        let p = s.lock().cluster.partition_of("hello");
        let other = {
            let st = s.lock();
            let r = &st.cluster.table().routes[p as usize];
            (1..=4).find(|n| r.leader() != Some(*n)).unwrap()
        };
        let r = s.handle(&req("GET", &format!("/node/n{other}/kv/hello"), ""));
        assert_eq!(r.status, 421, "{}", r.body);
        assert!(r.headers.iter().any(|(k, _)| k == "X-Leader"));
    }

    #[test]
    fn metrics_render_node_gauges() {
        let s = svc();
        s.handle(&req("PUT", "/kv/a", "1"));
        let m = s.render_metrics();
        assert!(m.contains("pr_node_partitions{node=\"n1\"} 8\n"), "{m}");
        assert!(m.contains("pr_kv_ops_total{op=\"put\",result=\"ok\"} 1\n"));
        assert!(m.contains("# TYPE pr_request_duration_seconds histogram"));
        assert!(m.contains("pr_replica_skew_ratio 1.000"));
    }
}
