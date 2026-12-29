//! The sidecar proxy as a real HTTP server on `std::net`.
//!
//! One listener serves everything, by path (a real Envoy sidecar uses
//! separate ports for inbound, outbound and admin, and iptables to send the
//! pod's traffic to them; one port keeps this lesson to one fixed port):
//!
//! `/outbound/` and `/admin/` are answered only to callers on loopback
//! (`403` for everybody else). They sign requests with this pod's identity
//! and change its config, and ask for no credential: the only caller with a
//! right to them is the pod's own app, and the containers of a pod share one
//! network namespace, so it (and nobody outside the pod) arrives on
//! loopback. Other pods share the port for the inbound path, where every
//! request must prove its identity.
//!
//! | Path | What it is |
//! |---|---|
//! | `/outbound/<path>` | The app's outbound calls: route `<path>`, pick an endpoint, sign the identity, retry, time out |
//! | `/health`, `/ready` | Liveness, and readiness (config applied, not draining) |
//! | `/metrics` | Prometheus text |
//! | `/admin/config` | `GET` the config, `POST` a snapshot or a delta (ACK 200, NACK 400, stale 409) |
//! | `/admin/drain`, `/admin/clusters`, `/admin/logs` | Start draining; endpoint health; recent access logs |
//! | anything else | Inbound: verify the caller's identity, authorize, forward to the app |
//!
//! Every request that is routed writes one JSON access log line with the W3C
//! trace id, the request id, the route, the upstream, the tries and a
//! response flag, and counts in the metrics. The decisions (routing, load balancing, retries,
//! budget, outlier detection) are [`crate::outbound`]; this file is the
//! plumbing around them.
//!
//! Author: Animesh Kumar Dubey

use crate::config::{encode, Applied, ConfigClient};
use crate::http::{exchange, json_string, Handler, Request, Response, SendError};
use crate::identity::{AuthError, AuthzPolicy, KeyRing, IDENTITY_HEADER, PEER_HEADER};
use crate::lifecycle::{ExitPolicy, Lifecycle, Phase};
use crate::metrics::{render_scalar, Histogram, LabeledCounter, LabeledGauge, LogBuffer, LogLine};
use crate::outbound::{drive, Flag, Outbound, Outcome, RetryStop};
use crate::trace::{IdGen, TRACEPARENT};
use std::collections::hash_map::RandomState;
use std::hash::{BuildHasher, Hasher};
use std::net::SocketAddr;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, RwLock};
use std::time::{Duration, Instant};

/// The header carrying the request id.
pub const REQUEST_ID: &str = "x-request-id";

/// Milliseconds, injected so tests can move time (token expiry, ejection).
pub type Clock = Arc<dyn Fn() -> u64 + Send + Sync>;

/// Wall-clock milliseconds since the Unix epoch.
pub fn system_clock() -> Clock {
    Arc::new(|| {
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_millis() as u64)
            .unwrap_or(0)
    })
}

/// A seed nobody has had before: `RandomState` is seeded by the operating
/// system. With a seed made from the pod's name alone, a restarted pod would
/// give out the trace and request ids of its last life again, and two
/// different requests would share one trace.
pub fn fresh_seed() -> u64 {
    RandomState::new().build_hasher().finish()
}

/// A clock that moves only when told (tests).
#[derive(Debug, Clone)]
pub struct ManualClock(Arc<AtomicU64>);

impl ManualClock {
    /// Starting at `ms`.
    pub fn new(ms: u64) -> Self {
        ManualClock(Arc::new(AtomicU64::new(ms)))
    }
    /// Move forward.
    pub fn advance(&self, ms: u64) {
        self.0.fetch_add(ms, Ordering::SeqCst);
    }
    /// The time.
    pub fn now(&self) -> u64 {
        self.0.load(Ordering::SeqCst)
    }
    /// As a [`Clock`].
    pub fn clock(&self) -> Clock {
        let c = self.0.clone();
        Arc::new(move || c.load(Ordering::SeqCst))
    }
}

/// How a sidecar is set up.
#[derive(Clone)]
pub struct SidecarConfig {
    /// The pod name (prefix of generated request ids).
    pub name: String,
    /// This pod's SPIFFE id (signed into outbound requests).
    pub identity: String,
    /// The app, for inbound requests (`None`: outbound only).
    pub app: Option<SocketAddr>,
    /// Who may call which path of the app.
    pub authz: AuthzPolicy,
    /// The mesh keys.
    pub keys: KeyRing,
    /// Lifetime of the identity tokens this sidecar signs.
    pub token_ttl_ms: u64,
    /// Deadline for the app to answer an inbound request.
    pub app_timeout_ms: u64,
    /// Inbound accepted this long after a drain starts.
    pub inbound_grace_ms: u64,
    /// When a draining sidecar may exit.
    pub exit: ExitPolicy,
    /// Seed of trace ids, request ids, backoff jitter and the endpoint the
    /// round robin starts at. Must be new at every start.
    pub seed: u64,
    /// Time.
    pub clock: Clock,
}

impl SidecarConfig {
    /// Defaults: 60 s tokens, 5 s app timeout, no inbound grace, exit when
    /// the app is done (max 30 s), a fresh seed, system clock.
    pub fn new(name: &str, identity: &str, keys: KeyRing) -> Self {
        SidecarConfig {
            name: name.to_string(),
            identity: identity.to_string(),
            app: None,
            authz: AuthzPolicy::default(),
            keys,
            token_ttl_ms: 60_000,
            app_timeout_ms: 5_000,
            inbound_grace_ms: 0,
            exit: ExitPolicy::WhenAppDone { max_ms: 30_000 },
            seed: fresh_seed(),
            clock: system_clock(),
        }
    }
}

/// The sidecar's metrics.
pub struct SidecarMetrics {
    /// Requests by direction (inbound, outbound), route and status.
    pub requests: LabeledCounter,
    /// Upstream tries by cluster and outcome.
    pub upstream_tries: LabeledCounter,
    /// Retries by cluster.
    pub retries: LabeledCounter,
    /// Retries refused by the budget, by cluster.
    pub budget_refused: LabeledCounter,
    /// Outlier ejections by cluster.
    pub ejections: LabeledCounter,
    /// Inbound identity failures by reason.
    pub identity_failures: LabeledCounter,
    /// Inbound authorization denials by route.
    pub authz_denied: LabeledCounter,
    /// Config pushes by type (full, delta) and result (ack, nack, stale).
    pub config_updates: LabeledCounter,
    /// Endpoints ejected now, by cluster (set when rendering).
    pub ejected: LabeledGauge,
    /// Latency of inbound requests (us).
    pub inbound_duration: Histogram,
    /// Latency of outbound requests, retries included (us).
    pub outbound_duration: Histogram,
    /// What the proxy itself adds to an inbound request: total minus the
    /// app's time (us).
    pub overhead: Histogram,
}

impl Default for SidecarMetrics {
    fn default() -> Self {
        SidecarMetrics {
            requests: LabeledCounter::new(&["direction", "route", "status"]),
            upstream_tries: LabeledCounter::new(&["cluster", "outcome"]),
            retries: LabeledCounter::new(&["cluster"]),
            budget_refused: LabeledCounter::new(&["cluster"]),
            ejections: LabeledCounter::new(&["cluster"]),
            identity_failures: LabeledCounter::new(&["reason"]),
            authz_denied: LabeledCounter::new(&["route"]),
            config_updates: LabeledCounter::new(&["type", "result"]),
            ejected: LabeledGauge::new(&["cluster"]),
            inbound_duration: Histogram::latency_us(),
            outbound_duration: Histogram::latency_us(),
            overhead: Histogram::latency_us(),
        }
    }
}

/// One sidecar.
pub struct Sidecar {
    cfg: SidecarConfig,
    keys: RwLock<KeyRing>,
    config: Mutex<ConfigClient>,
    outbound: Mutex<Outbound>,
    lifecycle: Mutex<Lifecycle>,
    ids: IdGen,
    seq: AtomicU64,
    inbound_active: AtomicI64,
    /// Metrics.
    pub metrics: SidecarMetrics,
    /// The last 1,000 access log lines.
    pub logs: LogBuffer,
    log_stderr: AtomicBool,
    extension: RwLock<Option<Handler>>,
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|p| p.into_inner())
}

fn safe_request_id(v: &str) -> bool {
    (1..=64).contains(&v.len())
        && v.bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b':'))
}

/// Headers that never pass from one hop to the next: the transport ones, and
/// the ones only a sidecar may set (identity, trace, request id). Case-insensitive: the
/// HTTP parser lowercases names, but a handler can be called with any
/// [`Request`], and `X-Mesh-Peer` must not slip past `x-mesh-peer`.
fn hop_by_hop(name: &str) -> bool {
    let name = name.to_ascii_lowercase();
    let name = name.as_str();
    matches!(
        name,
        "host"
            | "content-length"
            | "connection"
            | "transfer-encoding"
            | "keep-alive"
            | "proxy-connection"
            | "te"
            | "trailer"
            | "upgrade"
            | "expect"
    ) || name == IDENTITY_HEADER
        || name == PEER_HEADER
        || name == TRACEPARENT
        || name == REQUEST_ID
}

/// The caller's headers that pass on to the next hop.
fn passed_headers(req: &Request) -> Vec<(&str, &str)> {
    req.headers
        .iter()
        .filter(|(k, _)| !hop_by_hop(k))
        .map(|(k, v)| (k.as_str(), v.as_str()))
        .collect()
}

/// An upstream's answer as this hop's: status, body and every header, except
/// the transport ones and the `x-mesh-` ones, which this sidecar sets itself.
fn pass_on(status: u16, headers: Vec<(String, String)>, body: Vec<u8>) -> Response {
    let mut r = Response::bytes(status, body);
    r.headers = headers;
    r.headers
        .retain(|(k, _)| !hop_by_hop(k) && !k.to_ascii_lowercase().starts_with("x-mesh-"));
    r
}

/// Why `req`'s path must not be routed. The rules (routes, authorization)
/// compare path prefixes, so a path that means another one after somebody
/// normalizes it would get past them: `/inventory/items/../admin/reindex`
/// matches `/inventory/`, and an app that resolves the dots runs
/// `/inventory/admin/reindex`.
fn ambiguous_path(req: &Request) -> Option<&'static str> {
    let p = req.path.as_str();
    let Some(rest) = p.strip_prefix('/') else {
        return Some("the path must start with /");
    };
    if p.chars().any(char::is_control) {
        return Some("control character in the path");
    }
    let mut segments = rest.split(['/', '\\']).peekable();
    while let Some(s) = segments.next() {
        if s == "." || s == ".." || (s.is_empty() && segments.peek().is_some()) {
            return Some("'.', '..' and empty path segments are refused");
        }
    }
    // The outbound target is what follows /outbound as it was sent.
    if own(p) != own(&req.raw_target) {
        return Some("/outbound and /admin must not be percent-encoded");
    }
    None
}

/// The prefix of the paths only the pod itself may call, if `path` (or a
/// target with a query) is one of them.
fn own(path: &str) -> Option<&'static str> {
    let path = path.split('?').next().unwrap_or(path);
    if path == "/outbound" || path.starts_with("/outbound/") {
        Some("/outbound/")
    } else {
        path.starts_with("/admin/").then_some("/admin/")
    }
}

impl Sidecar {
    /// A sidecar with no config (not ready).
    pub fn new(cfg: SidecarConfig) -> Self {
        Sidecar {
            keys: RwLock::new(cfg.keys.clone()),
            config: Mutex::new(ConfigClient::new()),
            outbound: Mutex::new(Outbound::new(cfg.seed)),
            lifecycle: Mutex::new(Lifecycle::new(cfg.inbound_grace_ms, cfg.exit)),
            ids: IdGen::new(cfg.seed ^ 0x7ace),
            seq: AtomicU64::new(0),
            inbound_active: AtomicI64::new(0),
            metrics: SidecarMetrics::default(),
            logs: LogBuffer::new(1_000),
            log_stderr: AtomicBool::new(false),
            extension: RwLock::new(None),
            cfg,
        }
    }

    /// The pod name.
    pub fn name(&self) -> &str {
        &self.cfg.name
    }

    /// This pod's identity.
    pub fn identity(&self) -> &str {
        &self.cfg.identity
    }

    /// Also print every access log line on stderr.
    pub fn log_to_stderr(&self, on: bool) {
        self.log_stderr.store(on, Ordering::Relaxed);
    }

    /// Extra admin routes (`/admin/...` paths the sidecar does not know),
    /// used by the mesh demo.
    pub fn set_admin_extension(&self, h: Handler) {
        *self.extension.write().unwrap_or_else(|p| p.into_inner()) = Some(h);
    }

    /// Change the keys (rotation).
    pub fn with_keys<R>(&self, f: impl FnOnce(&mut KeyRing) -> R) -> R {
        f(&mut self.keys.write().unwrap_or_else(|p| p.into_inner()))
    }

    /// A token for this sidecar's identity, valid now.
    pub fn mint(&self) -> String {
        let now = (self.cfg.clock)();
        self.keys.read().unwrap_or_else(|p| p.into_inner()).mint(
            &self.cfg.identity,
            now,
            self.cfg.token_ttl_ms,
        )
    }

    /// The config version running (0: none).
    pub fn version(&self) -> u64 {
        lock(&self.config).version()
    }

    /// The lifecycle phase.
    pub fn phase(&self) -> Phase {
        lock(&self.lifecycle).phase()
    }

    /// Inbound requests the app is working on now.
    pub fn inbound_active(&self) -> i64 {
        self.inbound_active.load(Ordering::SeqCst)
    }

    /// Apply a pushed config document (ACK, NACK or stale). On ACK the new
    /// routes are swapped in atomically and the sidecar becomes ready.
    pub fn apply_config(&self, text: &str) -> Applied {
        let kind = if text.trim_start().starts_with("delta") {
            "delta"
        } else {
            "full"
        };
        let mut cc = lock(&self.config);
        let r = cc.apply_text(text);
        if let Applied::Ack(_) = r {
            let snap = cc.current().expect("acked").clone();
            lock(&self.outbound).set_snapshot(snap);
            lock(&self.lifecycle).on_config_applied();
        }
        drop(cc);
        self.metrics.config_updates.add(&[kind, r.as_str()], 1);
        let mut line = LogLine::new(
            (self.cfg.clock)(),
            if matches!(r, Applied::Ack(_)) {
                "info"
            } else {
                "warn"
            },
            "config",
        )
        .str("pod", &self.cfg.name)
        .str("type", kind)
        .str("result", r.as_str());
        match &r {
            Applied::Ack(v) => line = line.num("version", *v),
            Applied::Nack {
                kept,
                rejected,
                error,
            } => {
                line = line
                    .num("kept", *kept)
                    .num("rejected", *rejected)
                    .str("error", error)
            }
            Applied::Stale { kept, offered } => {
                line = line.num("kept", *kept).num("offered", *offered)
            }
            Applied::Lost { version } => line = line.num("version", *version),
        }
        self.log(line.finish());
        r
    }

    /// Start draining (SIGTERM): not ready, inbound refused after the grace
    /// period, outbound kept until [`Sidecar::wait_until_exit_allowed`].
    pub fn begin_drain(&self) {
        lock(&self.lifecycle).begin_drain((self.cfg.clock)());
    }

    /// Block until the exit policy allows exiting (polling every `poll`),
    /// then mark the sidecar stopped. The caller then stops the server.
    pub fn wait_until_exit_allowed(&self, poll: Duration) {
        loop {
            let ok = lock(&self.lifecycle)
                .may_exit((self.cfg.clock)(), self.inbound_active().max(0) as u64);
            if ok {
                lock(&self.lifecycle).stop();
                return;
            }
            std::thread::sleep(poll);
        }
    }

    fn log(&self, line: String) {
        if self.log_stderr.load(Ordering::Relaxed) {
            eprintln!("{line}");
        }
        self.logs.push(line);
    }

    fn request_id(&self, req: &Request) -> String {
        match req.header(REQUEST_ID) {
            Some(v) if safe_request_id(v) => v.to_string(),
            _ => format!(
                "{}-{:08x}-{}",
                self.cfg.name,
                crate::rng::mix(self.cfg.seed) as u32,
                self.seq.fetch_add(1, Ordering::Relaxed) + 1
            ),
        }
    }

    /// The HTTP handler.
    pub fn handler(self: Arc<Self>) -> Handler {
        Arc::new(move |req: &Request| self.handle(req))
    }

    /// Serve one request.
    pub fn handle(&self, req: &Request) -> Response {
        let p = req.path.as_str();
        if let Some(why) = ambiguous_path(req) {
            return Response::error(400, why);
        }
        if let Some(prefix) = own(p).filter(|_| !req.is_local()) {
            return self.refuse_remote(req, prefix);
        }
        match (req.method.as_str(), p) {
            (_, "/outbound") => Response::error(
                404,
                "outbound path needs a route, for example /outbound/inventory/items/1",
            ),
            (_, _) if p.starts_with("/outbound/") => self.outbound(req),
            ("GET", "/health") => Response::json(
                200,
                format!(
                    "{{\"status\":\"ok\",\"phase\":\"{}\"}}",
                    self.phase().as_str()
                ),
            ),
            ("GET", "/ready") => {
                let ready = lock(&self.lifecycle).is_ready();
                Response::json(
                    if ready { 200 } else { 503 },
                    format!(
                        "{{\"ready\":{ready},\"phase\":\"{}\",\"version\":{}}}",
                        self.phase().as_str(),
                        self.version()
                    ),
                )
            }
            ("GET", "/metrics") => {
                Response::text(200, "text/plain; version=0.0.4", self.render_metrics())
            }
            ("GET", "/admin/config") => {
                let cc = lock(&self.config);
                let text = cc.current().map(|s| encode(s)).unwrap_or_default();
                Response::json(
                    200,
                    format!(
                        "{{\"version\":{},\"acks\":{},\"nacks\":{},\"last_error\":{},\"config\":{}}}",
                        cc.version(),
                        cc.acks,
                        cc.nacks,
                        cc.last_error.as_deref().map_or("null".into(), json_string),
                        json_string(&text)
                    ),
                )
            }
            ("POST", "/admin/config") => {
                let text = String::from_utf8_lossy(&req.body).into_owned();
                match self.apply_config(&text) {
                    Applied::Ack(v) => Response::json(200, format!("{{\"ack\":{v}}}")),
                    Applied::Nack {
                        kept,
                        rejected,
                        error,
                    } => Response::json(
                        400,
                        format!(
                            "{{\"nack\":{rejected},\"kept\":{kept},\"error\":{}}}",
                            json_string(&error)
                        ),
                    ),
                    Applied::Stale { kept, offered } => {
                        Response::json(409, format!("{{\"stale\":{offered},\"kept\":{kept}}}"))
                    }
                    // Only the sender of a push can lose its answer.
                    Applied::Lost { .. } => Response::error(500, "no result"),
                }
            }
            ("POST", "/admin/drain") => {
                self.begin_drain();
                Response::json(200, format!("{{\"phase\":\"{}\"}}", self.phase().as_str()))
            }
            ("GET", "/admin/clusters") => Response::json(200, self.clusters_json()),
            ("GET", "/admin/logs") => {
                let n: usize = req.param("n").and_then(|v| v.parse().ok()).unwrap_or(20);
                let lines = self.logs.lines();
                let tail = &lines[lines.len().saturating_sub(n)..];
                Response::json(200, format!("[{}]", tail.join(",")))
            }
            (_, _) if p.starts_with("/admin/") => {
                let ext = self
                    .extension
                    .read()
                    .unwrap_or_else(|p| p.into_inner())
                    .clone();
                match ext {
                    Some(h) => h(req),
                    None => Response::error(404, "no such admin endpoint"),
                }
            }
            (_, "/health" | "/ready" | "/metrics") => Response::error(405, "method not allowed"),
            _ => self.inbound(req),
        }
    }

    /// `403` for a caller outside the pod on a path that is the pod's own.
    fn refuse_remote(&self, req: &Request, prefix: &str) -> Response {
        self.metrics.authz_denied.add(&[prefix], 1);
        let from = req.peer.map_or("-".to_string(), |ip| ip.to_string());
        self.log(
            LogLine::new((self.cfg.clock)(), "warn", "refused")
                .str("pod", &self.cfg.name)
                .str("route", prefix)
                .str("from", &from)
                .num("status", 403)
                .str("flags", Flag::Forbidden.as_str())
                .finish(),
        );
        Response::error(403, "only this pod's own app (loopback) may call this path")
            .with_header("x-mesh-flags", Flag::Forbidden.as_str())
    }

    fn clusters_json(&self) -> String {
        let now = (self.cfg.clock)();
        let ob = lock(&self.outbound);
        let mut parts = Vec::new();
        for (name, st) in ob.clusters() {
            let eps: Vec<String> = st
                .cluster()
                .endpoints
                .iter()
                .enumerate()
                .map(|(i, e)| {
                    format!(
                        "{{\"address\":{},\"ejected\":{}}}",
                        json_string(e),
                        st.is_ejected(i, now)
                    )
                })
                .collect();
            let (reqs, retries) = st.budget.window(now);
            parts.push(format!(
                "{{\"cluster\":{},\"endpoints\":[{}],\"ejections\":{},\"budget_window\":{{\"requests\":{reqs},\"retries\":{retries}}}}}",
                json_string(name),
                eps.join(","),
                st.ejections
            ));
        }
        format!(
            "{{\"version\":{},\"clusters\":[{}]}}",
            ob.version(),
            parts.join(",")
        )
    }

    fn outbound(&self, req: &Request) -> Response {
        let started = Instant::now();
        let rid = self.request_id(req);
        let (ctx, _) = self.ids.continue_or_start(req.header(TRACEPARENT));
        let path = &req.path["/outbound".len()..];
        let target = req
            .raw_target
            .strip_prefix("/outbound")
            .unwrap_or(path)
            .to_string();
        let routed = if lock(&self.lifecycle).accepts_outbound() {
            lock(&self.outbound).route(path)
        } else {
            Err(Flag::NoConfig)
        };
        let (route, cluster) = match routed {
            Ok(r) => r,
            Err(flag) => {
                let (status, msg) = match flag {
                    Flag::NoRoute => (404, "no route"),
                    _ => (503, "sidecar not ready: no config yet"),
                };
                let resp = Response::error(status, msg).with_header("x-mesh-flags", flag.as_str());
                return self.finish_outbound(
                    req,
                    &rid,
                    &ctx.trace_hex(),
                    ctx.span_id,
                    "no_route",
                    "-",
                    "-",
                    0,
                    flag,
                    resp,
                    started,
                );
            }
        };
        let token = self.mint();
        let traceparent = ctx.header();
        let mut headers = passed_headers(req);
        headers.push((TRACEPARENT, &traceparent));
        headers.push((REQUEST_ID, &rid));
        headers.push((IDENTITY_HEADER, &token));
        let clock = self.cfg.clock.clone();
        let call = drive(
            &self.outbound,
            &cluster,
            &req.method,
            &move || clock(),
            &mut |ms| std::thread::sleep(Duration::from_millis(ms)),
            &mut |endpoint, timeout_ms| {
                let Ok(addr) = endpoint.parse::<SocketAddr>() else {
                    return (Outcome::ConnectFailure, None);
                };
                match exchange(
                    addr,
                    &req.method,
                    &target,
                    &headers,
                    &req.body,
                    Duration::from_millis(timeout_ms),
                ) {
                    Ok(reply) => (Outcome::of_status(reply.0), Some(reply)),
                    Err(SendError::Connect) => (Outcome::ConnectFailure, None),
                    Err(SendError::Timeout) => (Outcome::Timeout, None),
                    Err(SendError::Protocol) => (Outcome::Status5xx, None),
                }
            },
        );
        let m = &self.metrics;
        for t in &call.tries {
            m.upstream_tries
                .add(&[&cluster.name, t.outcome.as_str()], 1);
            if t.ejected {
                m.ejections.add(&[&cluster.name], 1);
            }
        }
        if call.tries.len() > 1 {
            m.retries.add(&[&cluster.name], call.tries.len() as u64 - 1);
        }
        if call.stop == Some(RetryStop::Budget) {
            m.budget_refused.add(&[&cluster.name], 1);
        }
        let last = call.tries.last();
        let upstream = last.map_or("-".to_string(), |t| t.endpoint.clone());
        let resp = match call.reply {
            Some((status, h, body)) => pass_on(status, h, body),
            None => {
                let status = match last.map(|t| t.outcome) {
                    Some(Outcome::Timeout) => 504,
                    Some(Outcome::Status5xx) => 502,
                    _ => 503,
                };
                Response::json(
                    status,
                    format!(
                        "{{\"error\":\"upstream unavailable\",\"cluster\":{},\"flag\":\"{}\",\"tries\":{}}}",
                        json_string(&cluster.name),
                        call.flag.as_str(),
                        call.tries.len()
                    ),
                )
            }
        }
        .with_header("x-mesh-upstream", &upstream)
        .with_header("x-mesh-attempts", &call.tries.len().to_string())
        .with_header("x-mesh-flags", call.flag.as_str());
        self.finish_outbound(
            req,
            &rid,
            &ctx.trace_hex(),
            ctx.span_id,
            &route,
            &cluster.name,
            &upstream,
            call.tries.len(),
            call.flag,
            resp,
            started,
        )
    }

    #[allow(clippy::too_many_arguments)]
    fn finish_outbound(
        &self,
        req: &Request,
        rid: &str,
        trace: &str,
        span: u64,
        route: &str,
        cluster: &str,
        upstream: &str,
        tries: usize,
        flag: Flag,
        resp: Response,
        started: Instant,
    ) -> Response {
        let us = started.elapsed().as_micros() as u64;
        self.metrics.outbound_duration.observe(us);
        let status = resp.status.to_string();
        self.metrics.requests.add(&["outbound", route, &status], 1);
        let level = if resp.status >= 500 { "warn" } else { "info" };
        self.log(
            LogLine::new((self.cfg.clock)(), level, "access")
                .str("direction", "outbound")
                .str("pod", &self.cfg.name)
                .str("request_id", rid)
                .str("trace_id", trace)
                .str("span_id", &format!("{span:016x}"))
                .str("method", &req.method)
                .str("path", &req.path)
                .str("route", route)
                .str("cluster", cluster)
                .str("upstream", upstream)
                .num("tries", tries as u64)
                .num("status", resp.status as u64)
                .str("flags", flag.as_str())
                .num("duration_us", us)
                .finish(),
        );
        resp.with_header("X-Request-Id", rid)
    }

    fn inbound(&self, req: &Request) -> Response {
        let started = Instant::now();
        let now = (self.cfg.clock)();
        let rid = self.request_id(req);
        let (ctx, _) = self.ids.continue_or_start(req.header(TRACEPARENT));
        let reject = |status: u16, flag: Flag, route: &str, peer: &str, msg: String| {
            let resp = Response::json(status, msg).with_header("x-mesh-flags", flag.as_str());
            self.finish_inbound(
                req,
                &rid,
                &ctx.trace_hex(),
                ctx.span_id,
                route,
                peer,
                flag,
                0,
                resp,
                started,
            )
        };
        let accepts = {
            let lc = lock(&self.lifecycle);
            if lc.accepts_inbound(now) {
                None
            } else {
                Some(lc.phase())
            }
        };
        if let Some(phase) = accepts {
            let flag = if phase == Phase::Starting {
                Flag::NoConfig
            } else {
                Flag::Draining
            };
            return reject(
                503,
                flag,
                "other",
                "-",
                format!("{{\"error\":\"sidecar {}\"}}", phase.as_str()),
            );
        }
        let verified = match req.header(IDENTITY_HEADER) {
            None => Err(AuthError::Missing),
            Some(t) => self
                .keys
                .read()
                .unwrap_or_else(|p| p.into_inner())
                .verify(t, now),
        };
        let peer = match verified {
            Ok(p) => p,
            Err(e) => {
                self.metrics.identity_failures.add(&[e.as_str()], 1);
                return reject(
                    401,
                    Flag::Unauthenticated,
                    "other",
                    "-",
                    format!(
                        "{{\"error\":\"unauthenticated\",\"reason\":\"{}\"}}",
                        e.as_str()
                    ),
                );
            }
        };
        let route = match self.cfg.authz.check(&req.path, &peer.identity) {
            Ok(prefix) => prefix,
            Err(prefix) => {
                self.metrics.authz_denied.add(&[&prefix], 1);
                return reject(
                    403,
                    Flag::Forbidden,
                    &prefix,
                    &peer.identity,
                    format!(
                        "{{\"error\":\"forbidden\",\"peer\":{}}}",
                        json_string(&peer.identity)
                    ),
                );
            }
        };
        let Some(app) = self.cfg.app else {
            return reject(
                503,
                Flag::NoHealthyUpstream,
                &route,
                &peer.identity,
                "{\"error\":\"no app\"}".into(),
            );
        };
        let traceparent = ctx.header();
        let mut headers = passed_headers(req);
        headers.push((PEER_HEADER, &peer.identity));
        headers.push((TRACEPARENT, &traceparent));
        headers.push((REQUEST_ID, &rid));
        self.inbound_active.fetch_add(1, Ordering::SeqCst);
        let app_start = Instant::now();
        let result = exchange(
            app,
            &req.method,
            &req.raw_target,
            &headers,
            &req.body,
            Duration::from_millis(self.cfg.app_timeout_ms),
        );
        let app_us = app_start.elapsed().as_micros() as u64;
        self.inbound_active.fetch_sub(1, Ordering::SeqCst);
        let (resp, flag) = match result {
            Ok((status, h, body)) => (pass_on(status, h, body), Flag::None),
            Err(SendError::Timeout) => (Response::error(504, "app timeout"), Flag::UpstreamTimeout),
            Err(SendError::Connect) => (
                Response::error(503, "app unavailable"),
                Flag::ConnectFailure,
            ),
            // It broke off in the middle, or it is not HTTP.
            Err(SendError::Protocol) => (Response::error(502, "bad app answer"), Flag::None),
        };
        let total = self.finish_inbound(
            req,
            &rid,
            &ctx.trace_hex(),
            ctx.span_id,
            &route,
            &peer.identity,
            flag,
            app_us,
            resp,
            started,
        );
        let us = started.elapsed().as_micros() as u64;
        self.metrics.overhead.observe(us.saturating_sub(app_us));
        total
    }

    #[allow(clippy::too_many_arguments)]
    fn finish_inbound(
        &self,
        req: &Request,
        rid: &str,
        trace: &str,
        span: u64,
        route: &str,
        peer: &str,
        flag: Flag,
        app_us: u64,
        resp: Response,
        started: Instant,
    ) -> Response {
        let us = started.elapsed().as_micros() as u64;
        self.metrics.inbound_duration.observe(us);
        self.metrics
            .requests
            .add(&["inbound", route, &resp.status.to_string()], 1);
        let level = if resp.status >= 500 { "warn" } else { "info" };
        self.log(
            LogLine::new((self.cfg.clock)(), level, "access")
                .str("direction", "inbound")
                .str("pod", &self.cfg.name)
                .str("request_id", rid)
                .str("trace_id", trace)
                .str("span_id", &format!("{span:016x}"))
                .str("method", &req.method)
                .str("path", &req.path)
                .str("route", route)
                .str("peer", peer)
                .num("status", resp.status as u64)
                .str("flags", flag.as_str())
                .num("app_us", app_us)
                .num("duration_us", us)
                .finish(),
        );
        resp.with_header("X-Request-Id", rid)
    }

    /// `GET /metrics`.
    pub fn render_metrics(&self) -> String {
        let now = (self.cfg.clock)();
        // All at once: a cluster that left the config leaves the gauge too.
        let ejected = lock(&self.outbound)
            .clusters()
            .map(|(name, st)| (vec![name.clone()], st.ejected(now) as i64))
            .collect();
        self.metrics.ejected.replace(ejected);
        let m = &self.metrics;
        let mut out = String::new();
        m.requests.render_into(
            &mut out,
            "sidecar_requests_total",
            "Requests by direction, route (bounded: config routes or authz prefixes) and status.",
        );
        m.upstream_tries.render_into(
            &mut out,
            "sidecar_upstream_tries_total",
            "Upstream tries by cluster and outcome (ok, 5xx, timeout, connect_failure).",
        );
        m.retries
            .render_into(&mut out, "sidecar_retries_total", "Retries by cluster.");
        m.budget_refused.render_into(
            &mut out,
            "sidecar_retry_budget_exhausted_total",
            "Retries refused by the retry budget.",
        );
        m.ejections.render_into(
            &mut out,
            "sidecar_outlier_ejections_total",
            "Outlier ejections by cluster.",
        );
        m.ejected.render_into(
            &mut out,
            "sidecar_outlier_ejected_endpoints",
            "Endpoints ejected now.",
        );
        m.identity_failures.render_into(
            &mut out,
            "sidecar_identity_failures_total",
            "Inbound requests refused for their identity, by reason.",
        );
        m.authz_denied.render_into(
            &mut out,
            "sidecar_authz_denied_total",
            "Inbound requests refused by the authorization policy.",
        );
        m.config_updates.render_into(
            &mut out,
            "sidecar_config_updates_total",
            "Config pushes by type and result (ack, nack, stale).",
        );
        render_scalar(
            &mut out,
            "sidecar_config_version",
            "Config version running (0: none).",
            "gauge",
            self.version() as i64,
        );
        let phase = self.phase();
        render_scalar(
            &mut out,
            "sidecar_ready",
            "1 when ready (config applied, not draining).",
            "gauge",
            (phase == Phase::Ready) as i64,
        );
        render_scalar(
            &mut out,
            "sidecar_draining",
            "1 while draining.",
            "gauge",
            (phase == Phase::Draining) as i64,
        );
        render_scalar(
            &mut out,
            "sidecar_inbound_active",
            "Inbound requests in the app now.",
            "gauge",
            self.inbound_active(),
        );
        m.inbound_duration.render(
            &mut out,
            "sidecar_inbound_duration_seconds",
            "Inbound request latency.",
            1e6,
        );
        m.outbound_duration.render(
            &mut out,
            "sidecar_outbound_duration_seconds",
            "Outbound request latency, retries included.",
            1e6,
        );
        m.overhead.render(
            &mut out,
            "sidecar_overhead_seconds",
            "Latency the sidecar adds to an inbound request (total minus app time).",
            1e6,
        );
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::{encode, Cluster, Snapshot};
    use crate::identity::spiffe;
    use std::net::IpAddr;

    fn get(path: &str, headers: &[(&str, &str)]) -> Request {
        Request {
            method: "GET".into(),
            raw_target: path.into(),
            path: path.into(),
            query: Vec::new(),
            headers: headers
                .iter()
                .map(|(k, v)| (k.to_string(), v.to_string()))
                .collect(),
            body: Vec::new(),
            peer: Some(IpAddr::from([127, 0, 0, 1])),
        }
    }

    fn post(path: &str, body: &str) -> Request {
        Request {
            method: "POST".into(),
            body: body.as_bytes().to_vec(),
            ..get(path, &[])
        }
    }

    fn sidecar() -> Sidecar {
        let mut c = SidecarConfig::new(
            "orders-0",
            &spiffe("shop", "orders"),
            KeyRing::new("k1", b"s"),
        );
        c.clock = ManualClock::new(1_000_000).clock();
        Sidecar::new(c)
    }

    #[test]
    fn not_ready_until_a_config_is_acked_and_nacks_keep_it() {
        let s = sidecar();
        assert_eq!(s.handle(&get("/ready", &[])).status, 503);
        assert_eq!(s.handle(&get("/health", &[])).status, 200);
        let r = s.handle(&get("/outbound/inventory/1", &[]));
        assert_eq!(r.status, 503);
        assert!(r
            .headers
            .iter()
            .any(|(k, v)| k == "x-mesh-flags" && v == "NC"));
        let snap =
            Snapshot::new(1).with("/inventory/", Cluster::new("inventory", &["127.0.0.1:9"]));
        assert_eq!(s.handle(&post("/admin/config", &encode(&snap))).status, 200);
        assert_eq!(s.handle(&get("/ready", &[])).status, 200);
        let bad = encode(&snap)
            .replace("version 1", "version 2")
            .replace("route /inventory/ inventory", "route /inventory/ nowhere");
        let r = s.handle(&post("/admin/config", &bad));
        assert_eq!(r.status, 400);
        assert!(
            r.body_text().contains("\"kept\":1")
                && r.body_text().contains("unknown cluster nowhere"),
            "{}",
            r.body_text()
        );
        assert_eq!(
            s.handle(&post("/admin/config", &encode(&snap))).status,
            409,
            "stale"
        );
        assert_eq!(s.version(), 1);
        assert_eq!(s.handle(&get("/outbound/nope", &[])).status, 404);
        let m = s.render_metrics();
        assert!(
            m.contains("sidecar_config_updates_total{type=\"full\",result=\"nack\"} 1\n"),
            "{m}"
        );
        assert!(m.contains("sidecar_config_version 1\n") && m.contains("sidecar_ready 1\n"));
        assert!(s
            .logs
            .lines()
            .iter()
            .any(|l| l.contains("\"msg\":\"config\"") && l.contains("\"result\":\"nack\"")));
    }

    #[test]
    fn inbound_refuses_missing_bad_and_unauthorized_identities() {
        let mut c = SidecarConfig::new(
            "inv-0",
            &spiffe("shop", "inventory"),
            KeyRing::new("k1", b"s"),
        );
        let clock = ManualClock::new(1_000_000);
        c.clock = clock.clock();
        c.authz = AuthzPolicy::allow("/inventory/", &[&spiffe("shop", "orders")]);
        let s = Sidecar::new(c);
        s.apply_config("version 1\n");
        let r = s.handle(&get("/inventory/items/1", &[]));
        assert_eq!(r.status, 401);
        assert!(r.body_text().contains("missing"));
        let keys = KeyRing::new("k1", b"s");
        let web = keys.mint(&spiffe("shop", "web"), clock.now(), 60_000);
        let r = s.handle(&get("/inventory/items/1", &[(IDENTITY_HEADER, &web)]));
        assert_eq!(r.status, 403);
        let forged =
            KeyRing::new("k1", b"other").mint(&spiffe("shop", "orders"), clock.now(), 60_000);
        assert_eq!(
            s.handle(&get("/inventory/items/1", &[(IDENTITY_HEADER, &forged)]))
                .status,
            401
        );
        let m = s.render_metrics();
        assert!(m.contains("sidecar_identity_failures_total{reason=\"missing\"} 1\n"));
        assert!(m.contains("sidecar_identity_failures_total{reason=\"bad_signature\"} 1\n"));
        assert!(m.contains("sidecar_authz_denied_total{route=\"/inventory/\"} 1\n"));
        // A valid caller but no app behind the sidecar.
        let ok = keys.mint(&spiffe("shop", "orders"), clock.now(), 60_000);
        assert_eq!(
            s.handle(&get("/inventory/items/1", &[(IDENTITY_HEADER, &ok)]))
                .status,
            503
        );
        // Draining: refused with flag DRAIN.
        s.begin_drain();
        let r = s.handle(&get("/inventory/items/1", &[(IDENTITY_HEADER, &ok)]));
        assert_eq!(r.status, 503);
        assert!(r
            .headers
            .iter()
            .any(|(k, v)| k == "x-mesh-flags" && v == "DRAIN"));
        assert_eq!(s.handle(&get("/ready", &[])).status, 503);
    }

    #[test]
    fn outbound_and_admin_answer_only_the_pods_own_app() {
        let s = sidecar();
        let snap =
            Snapshot::new(1).with("/inventory/", Cluster::new("inventory", &["127.0.0.1:9"]));
        let from = |ip: Option<[u8; 4]>, mut r: Request| {
            r.peer = ip.map(IpAddr::from);
            s.handle(&r)
        };
        for ip in [Some([10, 0, 0, 7]), None] {
            for r in [
                post("/admin/config", &encode(&snap)),
                post("/admin/drain", ""),
                get("/admin/logs", &[]),
                get("/admin/demo/token", &[]),
                get("/outbound/inventory/items/1", &[]),
                get("/outbound", &[]),
            ] {
                let a = from(ip, r.clone());
                assert_eq!(a.status, 403, "{}", r.path);
                assert!(a.headers.contains(&("x-mesh-flags".into(), "RBAC".into())));
            }
            // Probes, scrapers and other pods come from outside.
            assert_eq!(from(ip, get("/health", &[])).status, 200);
            assert_eq!(from(ip, get("/metrics", &[])).status, 200);
        }
        assert_eq!((s.version(), s.phase()), (0, Phase::Starting));
        assert_eq!(s.metrics.authz_denied.get(&["/admin/"]), 8);
        let own = from(Some([127, 0, 0, 1]), post("/admin/config", &encode(&snap)));
        assert_eq!((own.status, s.version()), (200, 1));
    }

    #[test]
    fn a_cluster_that_leaves_the_config_leaves_the_ejection_gauge() {
        let s = sidecar();
        let mut c = Cluster::new("inventory", &["127.0.0.1:9"]);
        c.outlier.consecutive_errors = 1;
        s.apply_config(&encode(&Snapshot::new(1).with("/inventory/", c)));
        lock(&s.outbound).record("inventory", "127.0.0.1:9", Outcome::Timeout, 1_000_000);
        let line = "sidecar_outlier_ejected_endpoints{cluster=\"inventory\"} 1\n";
        assert!(s.render_metrics().contains(line));
        s.apply_config("version 2\n");
        assert!(!s
            .render_metrics()
            .contains("sidecar_outlier_ejected_endpoints{"));
    }

    #[test]
    fn a_restarted_pod_does_not_repeat_its_ids() {
        let start = || SidecarConfig::new("p", "spiffe://x", KeyRing::new("k1", b"s"));
        let (a, b) = (Sidecar::new(start()), Sidecar::new(start()));
        let r = get("/x", &[]);
        assert_ne!(a.request_id(&r), b.request_id(&r));
        assert_ne!(a.ids.new_trace().trace_id, b.ids.new_trace().trace_id);
    }

    #[test]
    fn request_ids_are_kept_when_safe_and_admin_paths_resolve() {
        assert!(safe_request_id("abc-1.2:3_x"));
        assert!(
            !safe_request_id("has space")
                && !safe_request_id("")
                && !safe_request_id(&"x".repeat(65))
        );
        assert!(hop_by_hop(PEER_HEADER) && hop_by_hop(IDENTITY_HEADER) && !hop_by_hop("accept"));
        let s = sidecar();
        assert_eq!(s.handle(&get("/admin/unknown", &[])).status, 404);
        s.set_admin_extension(Arc::new(|_: &Request| Response::json(200, "{}".into())));
        assert_eq!(s.handle(&get("/admin/unknown", &[])).status, 200);
        assert_eq!(s.handle(&post("/metrics", "")).status, 405);
        assert_eq!(s.handle(&get("/outbound", &[])).status, 404);
        let r = s.handle(&get("/admin/clusters", &[]));
        assert_eq!(r.body_text(), "{\"version\":0,\"clusters\":[]}");
        assert!(s
            .handle(&get("/admin/logs", &[]))
            .body_text()
            .starts_with('['));
    }
}
