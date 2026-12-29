//! The gateway: per-dependency and per-tenant bulkheads in front of three
//! simulated dependencies, behind a small JSON-over-HTTP API.
//!
//! | Method and path | Answer |
//! |---|---|
//! | `GET /health` | `{"status":"ok"}` |
//! | `GET /call/<dep>?tenant=<t>` | `200 {"dep":"a","tenant":"t1","latency_ms":5}`; `503` + `Retry-After` when the pool is full; `429` when the tenant holds its share of the pool; `504` when the dependency did not answer in time |
//! | `GET /pools` | every pool: kind, limit, in flight, waiting, rejections, tenants in flight |
//! | `GET /route?tenant=<t>` | the tenant's shuffle shard, and its cell in this process's own demo directory |
//! | `POST /admin/latency?dep=c&ms=2000` | make a dependency slow (or fast again) |
//! | `POST /admin/hold?dep=c`, `POST /admin/release?dep=c` | make calls to a dependency hang until released or timed out (for demos and tests) |
//! | `GET /metrics` | Prometheus text: pool occupancy gauges, rejections by pool and reason, calls by outcome, a latency histogram |
//!
//! A call goes through two bulkheads: the tenant's cap in that pool
//! ([`TenantLimiter`]), then the pool's semaphore ([`Semaphore`]), which may
//! queue it for up to `max_wait_ms`. The permit is held for the whole
//! dependency call and released (with the call's round-trip time, for an
//! adaptive limit) however the call ends.
//!
//! Every request that could be parsed gets an `X-Request-Id` (the client's,
//! if sane, or `req-<n>`) and writes one JSON log line with it. One that
//! could not is answered in [`crate::http`] and never gets here.
//!
//! There is no login: the caller names its own tenant and the admin
//! endpoints are open. A real gateway takes the tenant from a verified
//! credential (otherwise a new name per call walks past the cap) and keeps
//! such endpoints off the public port.
//!
//! Author: Animesh Kumar Dubey

use crate::bulkhead::{Reason, TenantLimiter};
use crate::http::{json_string, Handler, Request, Response};
use crate::limit::{FixedLimit, GradientLimit, Limit};
use crate::metrics::{render_scalar, Histogram, LabeledCounter, LabeledGauge, LogBuffer, LogLine};
use crate::semaphore::{Rejection, Semaphore};
use crate::shard::{CellRouter, ShuffleSharder};
use std::io::Write as _;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

/// One dependency's settings.
#[derive(Debug, Clone)]
pub struct DepConfig {
    /// Name used in paths and labels (`a`, `b`, `c`).
    pub name: String,
    /// Pool size (the starting limit when adaptive).
    pub limit: usize,
    /// Callers allowed to wait for a permit.
    pub max_waiting: usize,
    /// Simulated latency of one call.
    pub latency_ms: u64,
}

/// Settings for [`Gateway::new`].
#[derive(Debug, Clone)]
pub struct GatewayConfig {
    /// The dependencies.
    pub deps: Vec<DepConfig>,
    /// Use a gradient limit instead of a fixed one.
    pub adaptive: bool,
    /// How long a caller may wait in a pool's queue.
    pub max_wait_ms: u64,
    /// Share of a pool one tenant may hold (0 to 1).
    pub tenant_share: f64,
    /// A call that takes longer is abandoned (`504`).
    pub call_timeout_ms: u64,
    /// Workers in the fleet, for `/route`.
    pub workers: usize,
    /// Workers per shuffle shard, for `/route`.
    pub shard_size: usize,
    /// Cells, for `/route` (the workers are split evenly).
    pub cells: usize,
}

impl Default for GatewayConfig {
    fn default() -> Self {
        let dep = |name: &str, limit, latency_ms| DepConfig {
            name: name.to_string(),
            limit,
            max_waiting: 4,
            latency_ms,
        };
        GatewayConfig {
            deps: vec![dep("a", 16, 5), dep("b", 16, 8), dep("c", 8, 10)],
            adaptive: false,
            max_wait_ms: 50,
            tenant_share: 0.5,
            call_timeout_ms: 2_000,
            workers: 8,
            shard_size: 2,
            cells: 4,
        }
    }
}

struct Dep {
    name: String,
    sem: Arc<Semaphore>,
    tenants: Mutex<TenantLimiter<String>>,
    latency_ms: AtomicU64,
    held: Mutex<bool>,
    hold_cv: Condvar,
}

impl Dep {
    /// Make the "call": wait while held, then sleep for the latency.
    /// Returns false when the call took longer than `timeout`.
    fn invoke(&self, timeout: Duration) -> bool {
        let started = Instant::now();
        let g = self.held.lock().unwrap_or_else(|p| p.into_inner());
        let (g, res) = self
            .hold_cv
            .wait_timeout_while(g, timeout, |held| *held)
            .unwrap_or_else(|p| p.into_inner());
        drop(g);
        if res.timed_out() {
            return false;
        }
        let latency = Duration::from_millis(self.latency_ms.load(Ordering::Relaxed));
        let left = timeout.saturating_sub(started.elapsed());
        if latency > left {
            std::thread::sleep(left);
            return false;
        }
        std::thread::sleep(latency);
        true
    }

    fn set_hold(&self, on: bool) {
        *self.held.lock().unwrap_or_else(|p| p.into_inner()) = on;
        self.hold_cv.notify_all();
    }

    fn tenants(&self) -> MutexGuard<'_, TenantLimiter<String>> {
        self.tenants.lock().unwrap_or_else(|p| p.into_inner())
    }

    /// Count one more call for `tenant`, unless it is at its cap.
    fn enter<'a>(&'a self, tenant: &'a String, pool_limit: usize) -> Option<TenantSlot<'a>> {
        // Built only after a yes: a slot made for a refused call would leave
        // on drop and give away a place that somebody else still holds.
        if !self.tenants().try_enter(tenant, pool_limit) {
            return None;
        }
        Some(TenantSlot { dep: self, tenant })
    }
}

/// One call counted against a tenant's share. Dropping it leaves, so an
/// early return or a panic in the dependency's client cannot keep the count
/// (the permit has the same guard, see [`crate::semaphore::Permit`]).
struct TenantSlot<'a> {
    dep: &'a Dep,
    tenant: &'a String,
}

impl Drop for TenantSlot<'_> {
    fn drop(&mut self) {
        self.dep.tenants().leave(self.tenant);
    }
}

/// The gateway's own metrics.
pub struct GatewayMetrics {
    /// HTTP requests by endpoint and status code.
    pub requests: LabeledCounter,
    /// Dependency calls by pool and outcome (`ok`, `timeout`, `rejected`).
    pub calls: LabeledCounter,
    /// Rejections by pool and reason (`full`, `queue_timeout`, `tenant_cap`).
    pub rejections: LabeledCounter,
    /// Request latency in microseconds (rendered in seconds).
    pub latency_us: Histogram,
}

/// The gateway service.
pub struct Gateway {
    deps: Vec<Dep>,
    cfg: GatewayConfig,
    sharder: ShuffleSharder,
    cells: Mutex<CellRouter>,
    metrics: GatewayMetrics,
    next_request: AtomicU64,
    logs: LogBuffer,
    log_to_stderr: AtomicBool,
}

/// Lines kept by [`Gateway::recent_logs`].
pub const LOG_LINES_KEPT: usize = 512;

/// Most tenants the demo cell directory remembers. `GET /route` places a new
/// name, so without a bound anybody could fill the memory with made-up ones.
pub const MAX_PLACED_TENANTS: usize = 10_000;

const ENDPOINTS: [&str; 6] = ["health", "metrics", "call", "pools", "route", "admin"];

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

impl Gateway {
    /// Build the gateway.
    pub fn new(cfg: GatewayConfig) -> Self {
        let deps = cfg
            .deps
            .iter()
            .map(|d| {
                let limit: Box<dyn Limit> = if cfg.adaptive {
                    Box::new(GradientLimit::new(
                        d.limit,
                        1,
                        d.limit * 4,
                        cfg.call_timeout_ms * 1000,
                    ))
                } else {
                    Box::new(FixedLimit(d.limit))
                };
                Dep {
                    name: d.name.clone(),
                    sem: Semaphore::new(&d.name, limit, d.max_waiting),
                    tenants: Mutex::new(TenantLimiter::new(cfg.tenant_share)),
                    latency_ms: AtomicU64::new(d.latency_ms),
                    held: Mutex::new(false),
                    hold_cv: Condvar::new(),
                }
            })
            .collect();
        let workers = cfg.workers.max(1);
        let cells = cfg.cells.clamp(1, workers);
        Gateway {
            deps,
            sharder: ShuffleSharder::new(workers, cfg.shard_size.clamp(1, workers), 7),
            cells: Mutex::new(CellRouter::new(cells, workers / cells)),
            cfg,
            metrics: GatewayMetrics {
                requests: LabeledCounter::new(&["endpoint", "status"]),
                calls: LabeledCounter::new(&["pool", "outcome"]),
                rejections: LabeledCounter::new(&["pool", "reason"]),
                latency_us: Histogram::latency_us(),
            },
            next_request: AtomicU64::new(0),
            logs: LogBuffer::new(LOG_LINES_KEPT),
            log_to_stderr: AtomicBool::new(false),
        }
    }

    /// The gateway's metrics.
    pub fn metrics(&self) -> &GatewayMetrics {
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
            // Not `eprintln!`: it panics when standard error is closed, and a
            // lost log reader must not fail requests.
            let _ = writeln!(std::io::stderr(), "{line}");
        }
        self.logs.push(line);
    }

    fn dep(&self, name: &str) -> Option<&Dep> {
        self.deps.iter().find(|d| d.name == name)
    }

    /// This gateway as an HTTP handler: request id header, one structured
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
            // A 503 from a full pool is the bulkhead doing its job (load
            // shed on purpose), so it is a warning; a 504 or a 500 is not.
            let level = match resp.status {
                503 => "warn",
                500.. => "error",
                400.. => "warn",
                _ => "info",
            };
            let mut line = LogLine::new(now_ms(), level, "request")
                .str("request_id", &rid)
                .str("method", &req.method)
                .str("path", &req.path);
            if let Some(t) = req.param("tenant") {
                line = line.str("tenant", t);
            }
            line = line
                .num("status", resp.status as u64)
                .num("duration_us", us);
            if resp.status >= 400 {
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
            ("GET", ["pools"]) => Response::json(200, self.pools_json()),
            ("GET", ["call", dep]) => self.call(dep, req.param("tenant")),
            ("GET", ["route"]) => self.route(req.param("tenant")),
            ("POST", ["admin", action]) => self.admin(action, req),
            (_, ["health"] | ["metrics"] | ["pools"] | ["call", _] | ["route"]) => {
                Response::error(405, "method not allowed").with_header("Allow", "GET")
            }
            (_, ["admin", _]) => {
                Response::error(405, "method not allowed").with_header("Allow", "POST")
            }
            _ => Response::error(404, "no such endpoint"),
        }
    }

    fn call(&self, dep_name: &str, tenant: Option<&str>) -> Response {
        let Some(dep) = self.dep(dep_name) else {
            return Response::error(404, "no such dependency");
        };
        let Some(tenant) = tenant.filter(|t| sane_id(t)) else {
            return Response::error(400, "tenant must be 1 to 64 of [A-Za-z0-9._-]");
        };
        let tenant = tenant.to_string();
        let limit = dep.sem.snapshot().limit;
        // Held until this function returns, whichever way it does.
        let Some(_slot) = dep.enter(&tenant, limit) else {
            self.reject(dep, Reason::TenantCap);
            return Response::json(
                429,
                format!(
                    "{{\"error\":\"tenant holds its share of the pool\",\"pool\":{},\"reason\":\"tenant_cap\"}}",
                    json_string(&dep.name)
                ),
            )
            .with_header("Retry-After", "1");
        };
        let permit = match dep.sem.acquire(Duration::from_millis(self.cfg.max_wait_ms)) {
            Ok(p) => p,
            Err(Rejection(reason)) => {
                self.reject(dep, reason);
                return Response::json(
                    503,
                    format!(
                        "{{\"error\":\"bulkhead full\",\"pool\":{},\"reason\":{}}}",
                        json_string(&dep.name),
                        json_string(reason.as_str())
                    ),
                )
                .with_header("Retry-After", "1");
            }
        };
        let started = Instant::now();
        let ok = dep.invoke(Duration::from_millis(self.cfg.call_timeout_ms));
        let ms = started.elapsed().as_millis() as u64;
        permit.finish(!ok);
        let outcome = if ok { "ok" } else { "timeout" };
        self.metrics.calls.add(&[&dep.name, outcome], 1);
        if !ok {
            return Response::error(504, "dependency did not answer in time");
        }
        Response::json(
            200,
            format!(
                "{{\"dep\":{},\"tenant\":{},\"latency_ms\":{ms}}}",
                json_string(&dep.name),
                json_string(&tenant)
            ),
        )
    }

    fn reject(&self, dep: &Dep, reason: Reason) {
        self.metrics.calls.add(&[&dep.name, "rejected"], 1);
        self.metrics
            .rejections
            .add(&[&dep.name, reason.as_str()], 1);
    }

    fn route(&self, tenant: Option<&str>) -> Response {
        let Some(tenant) = tenant.filter(|t| sane_id(t)) else {
            return Response::error(400, "tenant must be 1 to 64 of [A-Za-z0-9._-]");
        };
        let shard = self.sharder.shard(tenant);
        let mut cells = self.cells.lock().unwrap_or_else(|p| p.into_inner());
        let cell = match cells.cell_of(tenant) {
            None if cells.tenants() < MAX_PLACED_TENANTS => Some(cells.place(tenant)),
            known => known,
        };
        let workers = cell.map_or(Vec::new(), |c| cells.cells()[c].workers.clone());
        drop(cells);
        let cell = cell.map_or("null".to_string(), |c| c.to_string());
        let list = |v: &[usize]| {
            v.iter()
                .map(|w| w.to_string())
                .collect::<Vec<_>>()
                .join(",")
        };
        Response::json(
            200,
            format!(
                "{{\"tenant\":{},\"shard\":[{}],\"cell\":{cell},\"cell_workers\":[{}],\"combinations\":{}}}",
                json_string(tenant),
                list(&shard),
                list(&workers),
                self.sharder.combinations()
            ),
        )
    }

    fn admin(&self, action: &str, req: &Request) -> Response {
        let Some(dep) = req.param("dep").and_then(|d| self.dep(d)) else {
            return Response::error(400, "dep must name a dependency");
        };
        match action {
            "latency" => match req.param("ms").and_then(|m| m.parse::<u64>().ok()) {
                Some(ms) if ms <= 600_000 => {
                    dep.latency_ms.store(ms, Ordering::Relaxed);
                    Response::json(
                        200,
                        format!("{{\"dep\":{},\"latency_ms\":{ms}}}", json_string(&dep.name)),
                    )
                }
                _ => Response::error(400, "ms must be an integer from 0 to 600000"),
            },
            "hold" | "release" => {
                dep.set_hold(action == "hold");
                Response::json(
                    200,
                    format!(
                        "{{\"dep\":{},\"held\":{}}}",
                        json_string(&dep.name),
                        action == "hold"
                    ),
                )
            }
            _ => Response::error(404, "no such admin action"),
        }
    }

    /// Every pool's state as JSON.
    pub fn pools_json(&self) -> String {
        let items: Vec<String> = self
            .deps
            .iter()
            .map(|d| {
                let s = d.sem.snapshot();
                let t = d.tenants();
                format!(
                    "{{\"pool\":{},\"kind\":{},\"limit\":{},\"in_flight\":{},\"waiting\":{},\"max_waiting\":{},\"admitted\":{},\"rejected_full\":{},\"rejected_queue_timeout\":{},\"rejected_tenant_cap\":{},\"tenants_in_flight\":{},\"max_tenant_in_flight\":{},\"tenant_cap\":{},\"latency_ms\":{}}}",
                    json_string(&s.name),
                    json_string(s.kind),
                    s.limit,
                    s.in_flight,
                    s.waiting,
                    s.max_waiting,
                    s.admitted,
                    s.rejected_full,
                    s.rejected_timeout,
                    t.rejected(),
                    t.active_tenants(),
                    t.max_held(),
                    t.cap(s.limit),
                    d.latency_ms.load(Ordering::Relaxed)
                )
            })
            .collect();
        format!("{{\"pools\":[{}]}}", items.join(","))
    }

    /// The metrics in the Prometheus text exposition format.
    pub fn render_metrics(&self) -> String {
        let m = &self.metrics;
        let mut out = String::new();
        render_scalar(
            &mut out,
            "bulkhead_adaptive",
            "1 if the pools use an adaptive (gradient) limit, 0 if fixed.",
            "gauge",
            self.cfg.adaptive as i64,
        );
        let gauges: [(&str, &str, LabeledGauge); 7] = [
            (
                "bulkhead_pool_in_flight",
                "Calls holding a permit, per pool.",
                LabeledGauge::new(&["pool"]),
            ),
            (
                "bulkhead_pool_limit",
                "Current concurrency limit, per pool.",
                LabeledGauge::new(&["pool"]),
            ),
            (
                "bulkhead_pool_waiting",
                "Callers waiting for a permit, per pool.",
                LabeledGauge::new(&["pool"]),
            ),
            (
                "bulkhead_pool_max_waiting",
                "Wait-queue bound, per pool.",
                LabeledGauge::new(&["pool"]),
            ),
            (
                "bulkhead_pool_utilization_percent",
                "In flight as a percentage of the limit, per pool.",
                LabeledGauge::new(&["pool"]),
            ),
            (
                "bulkhead_pool_tenants_in_flight",
                "Distinct tenants with a call in the pool (running or waiting), per pool.",
                LabeledGauge::new(&["pool"]),
            ),
            (
                "bulkhead_pool_max_tenant_in_flight",
                "Most calls one tenant has in the pool (running or waiting), per pool.",
                LabeledGauge::new(&["pool"]),
            ),
        ];
        for d in &self.deps {
            let s = d.sem.snapshot();
            let t = d.tenants();
            let p = [d.name.as_str()];
            gauges[0].2.set(&p, s.in_flight as i64);
            gauges[1].2.set(&p, s.limit as i64);
            gauges[2].2.set(&p, s.waiting as i64);
            gauges[3].2.set(&p, s.max_waiting as i64);
            gauges[4]
                .2
                .set(&p, (100 * s.in_flight / s.limit.max(1)) as i64);
            gauges[5].2.set(&p, t.active_tenants() as i64);
            gauges[6].2.set(&p, t.max_held() as i64);
        }
        for (name, help, g) in &gauges {
            g.render_into(&mut out, name, help);
        }
        m.calls.render_into(
            &mut out,
            "bulkhead_calls_total",
            "Dependency calls by pool and outcome (ok, timeout, rejected).",
        );
        m.rejections.render_into(
            &mut out,
            "bulkhead_rejections_total",
            "Calls refused by a bulkhead, by pool and reason.",
        );
        m.requests.render_into(
            &mut out,
            "bulkhead_http_requests_total",
            "HTTP requests by endpoint and status.",
        );
        m.latency_us.render(
            &mut out,
            "bulkhead_request_duration_seconds",
            "Time to handle one request.",
            1e6,
        );
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn get(path: &str) -> Request {
        let (p, q) = path.split_once('?').unwrap_or((path, ""));
        Request {
            method: "GET".into(),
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
            body: vec![],
        }
    }

    fn fast() -> Gateway {
        let mut cfg = GatewayConfig::default();
        for d in &mut cfg.deps {
            d.latency_ms = 0;
        }
        Gateway::new(cfg)
    }

    #[test]
    fn calls_succeed_and_are_counted() {
        let g = fast();
        let r = g.handle(&get("/call/a?tenant=t1"));
        assert_eq!(r.status, 200, "{}", r.body);
        assert!(r.body.starts_with("{\"dep\":\"a\",\"tenant\":\"t1\""));
        assert_eq!(g.metrics().calls.get(&["a", "ok"]), 1);
        let m = g.render_metrics();
        assert!(m.contains("bulkhead_pool_limit{pool=\"a\"} 16\n"));
        assert!(m.contains("bulkhead_pool_in_flight{pool=\"c\"} 0\n"));
        assert!(m.contains("bulkhead_calls_total{pool=\"a\",outcome=\"ok\"} 1\n"));
    }

    #[test]
    fn bad_requests() {
        let g = fast();
        assert_eq!(g.handle(&get("/call/zzz?tenant=t")).status, 404);
        assert_eq!(g.handle(&get("/call/a")).status, 400);
        assert_eq!(g.handle(&get("/call/a?tenant=bad%20name")).status, 400);
        assert_eq!(g.handle(&get("/nope")).status, 404);
        let mut post = get("/call/a?tenant=t");
        post.method = "POST".into();
        assert_eq!(g.handle(&post).status, 405);
        assert_eq!(g.handle(&get("/admin/hold?dep=a")).status, 405);
        let mut admin = get("/admin/latency?dep=a&ms=x");
        admin.method = "POST".into();
        assert_eq!(g.handle(&admin).status, 400);
        admin.path = "/admin/nothing".into();
        assert_eq!(g.handle(&admin).status, 404);
        let mut admin = get("/admin/latency?dep=q&ms=1");
        admin.method = "POST".into();
        assert_eq!(g.handle(&admin).status, 400);
    }

    #[test]
    fn route_gives_a_stable_shard_and_cell() {
        let g = fast();
        let a = g.handle(&get("/route?tenant=acme"));
        let b = g.handle(&get("/route?tenant=acme"));
        assert_eq!(a.status, 200);
        assert_eq!(a.body, b.body);
        assert!(a.body.contains("\"combinations\":28"), "{}", a.body);
        assert_eq!(g.handle(&get("/route")).status, 400);
    }

    #[test]
    fn a_held_call_ends_at_the_call_timeout() {
        let g = Gateway::new(GatewayConfig {
            call_timeout_ms: 20,
            ..GatewayConfig::default()
        });
        g.dep("c").unwrap().set_hold(true);
        assert_eq!(g.handle(&get("/call/c?tenant=t")).status, 504);
        assert_eq!(g.dep("c").unwrap().sem.snapshot().in_flight, 0);
    }

    #[test]
    fn a_panicking_call_gives_back_the_tenants_share() {
        let g = fast();
        let dep = g.dep("c").unwrap();
        let tenant = "t".to_string();
        for _ in 0..10 {
            let r = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                let _slot = dep.enter(&tenant, 8).expect("under the cap of 4");
                panic!("dependency client blew up");
            }));
            assert!(r.is_err());
        }
        assert_eq!(dep.tenants().held(&tenant), 0);
    }

    #[test]
    fn a_slow_dependency_times_out_and_feeds_a_drop() {
        let mut cfg = GatewayConfig {
            call_timeout_ms: 20,
            ..GatewayConfig::default()
        };
        cfg.deps[2].latency_ms = 10_000;
        let g = Gateway::new(cfg);
        let r = g.handle(&get("/call/c?tenant=t"));
        assert_eq!(r.status, 504);
        assert_eq!(g.metrics().calls.get(&["c", "timeout"]), 1);
        assert!(g
            .pools_json()
            .contains("\"pool\":\"c\",\"kind\":\"fixed\",\"limit\":8,\"in_flight\":0"));
    }

    #[test]
    fn endpoint_labels_are_bounded() {
        assert_eq!(endpoint("/call/a"), "call");
        assert_eq!(endpoint("/random/junk"), "other");
        assert!(sane_id("tenant-1.a_b"));
        assert!(!sane_id(""));
        assert!(!sane_id(&"x".repeat(65)));
    }
}
