//! The geo service: three simulated regions behind one JSON-over-HTTP API.
//! Every request says where the client is (`from`), the router picks the
//! region that serves it, and the answer says which region did and what
//! it cost on the virtual clock.
//!
//! | Method and path | Answer |
//! |---|---|
//! | `GET /health` | `{"status":"ok","regions_up":3,...}` |
//! | `PUT /kv/{key}?from=europe` (body: the value) | `200` written in the serving region (or its home, with the home strategy) |
//! | `GET /kv/{key}?from=us` | `200 {"value":...}`, `404` no value |
//! | `POST /counters/{key}/incr?by=1`, `GET /counters/{key}` | a counter (a PN-counter with the CRDT strategy, a read-modify-write register otherwise) |
//! | `POST /sets/{key}/add?elem=x`, `POST /sets/{key}/remove?elem=x`, `GET /sets/{key}` | a set (an OR-set with the CRDT strategy) |
//! | `POST /usernames/{name}?user=alice`, `GET /usernames/{name}` | claim a globally unique name (`409` taken) |
//! | `GET /regions` | per region: up, in rotation, applied version vector, log, inbound backlog and lag |
//! | `GET /metrics` | Prometheus text |
//! | `POST /admin/crash?region=us-east`, `POST /admin/recover?region=us-east` | crash a region (it keeps its disk) or bring it back |
//! | `POST /admin/partition?isolate=us-east` (or `?a=us-east&b=ap-south,eu-west`), `POST /admin/heal` | cut or heal links |
//! | `POST /admin/drain?region=..`, `POST /admin/undrain?region=..` | planned evacuation |
//! | `POST /admin/link?a=..&b=..&latency_ms=..&loss=..` | change one link (both directions) |
//! | `POST /admin/move?group=user:42&to=eu-west&mode=safe` | move a group's home (`mode=naive` flips without waiting) |
//! | `POST /admin/anti-entropy?a=..&b=..` | one Merkle-tree exchange |
//! | `POST /admin/clock/advance?ms=N` | run the virtual clock: replication, probes, failover |
//!
//! `from` is `india`, `europe` or `us` (default `us`); `region` pins the
//! request to one region, bypassing the router and client failover.
//!
//! **Session tokens**: every answer carries `X-Session-Token` (a version
//! vector such as `ap-south:3,eu-west:0,us-east:7`). Send it back and a
//! read waits until the serving region has applied everything in it, or is
//! forwarded to a region that has: read your writes across regions.
//!
//! **Time**: the regions run on a virtual clock that moves only while a
//! request is served or on `/admin/clock/advance`, so `latency_ms` in the
//! answers is simulated (60 ms one way between ap-south and eu-west), not
//! how long the HTTP call took.
//!
//! Every response to a request that could be parsed carries an
//! `X-Request-Id` (the client's, if sane, or `req-<n>`), and each of those
//! requests writes one JSON log line with it and the region that served it.
//!
//! There is no login: whoever reaches the port can use `/admin` as well.
//! The service binds to 127.0.0.1 unless told otherwise; keep it there.
//!
//! Author: Animesh Kumar Dubey

use crate::directory::is_group;
use crate::geo::{Config, Geo, Op, OpResult, Outcome, Request as GeoRequest, Strategy};
use crate::http::{json_string, Handler, Request, Response};
use crate::metrics::{
    render_histograms, render_scalar, Histogram, LabeledCounter, LabeledGauge, LogBuffer, LogLine,
};
use crate::net::{location_index, LOCATIONS};
use crate::session::VersionVector;
use crate::store::{region_index, N, REGION_NAMES};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::{Instant, SystemTime, UNIX_EPOCH};

/// Largest value accepted by `PUT /kv/{key}`.
pub const MAX_VALUE_BYTES: usize = 64 * 1024;
/// Longest key, set element, name or user accepted.
pub const MAX_KEY_BYTES: usize = 128;
/// Lines kept by [`GeoService::recent_logs`].
pub const LOG_LINES_KEPT: usize = 512;
/// Longest `/admin/clock/advance` step.
pub const MAX_ADVANCE_MS: u64 = 600_000;

const ENDPOINTS: [&str; 8] = [
    "health",
    "metrics",
    "kv",
    "counters",
    "sets",
    "usernames",
    "regions",
    "admin",
];

/// Label for the HTTP request counter: a fixed set, so random paths cannot
/// create new time series.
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

/// Keys (and set elements, names, users) are 1 to 128 bytes of letters,
/// digits, `_`, `-`, `.` and `:`. A key `user:{id}:...` belongs to that
/// user's group (homed together); anything else is hashed to a shard.
pub fn valid_key(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= MAX_KEY_BYTES
        && s.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_' || b == b'.' || b == b':')
}

/// `/kv/uname:...` would be a second way to a name's owner, without the
/// claim that keeps names unique.
fn is_name_key(key: &str) -> bool {
    key.starts_with("uname:")
}

const KEY_RULE: &str = "must be 1 to 128 letters, digits, '_', '-', '.' or ':'";

/// The engine key for a counter (keys are typed by name, so a counter and
/// a register can never share one).
pub fn counter_key(key: &str) -> String {
    format!("{key}#counter")
}

/// The engine key for a set.
pub fn set_key(key: &str) -> String {
    format!("{key}#set")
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

/// Buckets for the simulated latency: fine around local answers (5 to 20
/// ms) and one or two cross-region round trips (80 to 250 ms), up to the
/// timeouts.
pub fn geo_latency() -> Histogram {
    Histogram::new(vec![
        2_000, 5_000, 10_000, 15_000, 20_000, 30_000, 50_000, 80_000, 100_000, 125_000, 150_000,
        200_000, 250_000, 400_000, 600_000, 1_000_000, 2_000_000,
    ])
}

/// Request metrics kept by the service (the engine keeps its own counts,
/// read at scrape time).
pub struct ServiceMetrics {
    /// Requests by `op`, answering `region` (`none` if no region answered)
    /// and `outcome`.
    pub requests: LabeledCounter,
    /// Simulated latency of answered requests served by the client's
    /// nearest region on the first try (`local`) and of the rest (`remote`).
    pub latency: [Histogram; 2],
    /// HTTP requests by endpoint and status code.
    pub http: LabeledCounter,
    /// Wall-clock time to handle one HTTP request, microseconds.
    pub http_latency_us: Histogram,
}

/// The service.
pub struct GeoService {
    geo: Mutex<Geo>,
    metrics: ServiceMetrics,
    next_request: AtomicU64,
    logs: LogBuffer,
    log_to_stderr: AtomicBool,
}

fn region_param(req: &Request, name: &str) -> Result<Option<usize>, Response> {
    match req.param(name) {
        None => Ok(None),
        Some(r) => region_index(r).map(Some).ok_or_else(|| {
            Response::error(
                400,
                &format!("{name} must be one of {}", REGION_NAMES.join(", ")),
            )
        }),
    }
}

fn region_list(s: &str) -> Option<Vec<usize>> {
    s.split(',').map(region_index).collect()
}

impl GeoService {
    /// Build the service around a fresh engine.
    pub fn new(cfg: Config) -> Self {
        GeoService {
            geo: Mutex::new(Geo::new(cfg)),
            metrics: ServiceMetrics {
                requests: LabeledCounter::new(&["op", "region", "outcome"]),
                latency: [geo_latency(), geo_latency()],
                http: LabeledCounter::new(&["endpoint", "status"]),
                http_latency_us: Histogram::latency_us(),
            },
            next_request: AtomicU64::new(0),
            logs: LogBuffer::new(LOG_LINES_KEPT),
            log_to_stderr: AtomicBool::new(false),
        }
    }

    /// The lesson's defaults with the CRDT strategy.
    pub fn default_service() -> Self {
        GeoService::new(Config::lesson(Strategy::Crdt))
    }

    /// The engine (locked).
    pub fn geo(&self) -> MutexGuard<'_, Geo> {
        self.geo.lock().unwrap_or_else(|e| e.into_inner())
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
            let data = matches!(ep, "kv" | "counters" | "sets" | "usernames");
            // 404 for a missing key, 409 for a taken name and 503/504 from
            // the regions are answers about the data, not service errors.
            let level = match resp.status {
                503 | 504 if data => "warn",
                500.. => "error",
                404 | 409 if data => "info",
                400.. => "warn",
                _ => "info",
            };
            let mut line = LogLine::new(now_ms(), level, "request")
                .str("request_id", &rid)
                .str("method", &req.method)
                .str("path", &req.path);
            for h in [
                "X-From",
                "X-Region",
                "X-Executed-At",
                "X-Outcome",
                "X-Simulated-Latency-Ms",
            ] {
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
            if resp.status >= 400 && !(data && matches!(resp.status, 404 | 409 | 503 | 504)) {
                line = line.str("error", &resp.body);
            }
            self.log(line.finish());
            resp.with_header("X-Request-Id", &rid)
        })
    }

    /// Route one request (no sockets needed, so it can be unit-tested).
    pub fn handle(&self, req: &Request) -> Response {
        let segments: Vec<&str> = req.path.trim_matches('/').split('/').collect();
        let m = req.method.as_str();
        match (m, segments.as_slice()) {
            ("GET", ["health"]) => self.health(),
            ("GET", ["metrics"]) => Response::text(
                200,
                "text/plain; version=0.0.4; charset=utf-8",
                self.render_metrics(),
            ),
            ("GET", ["regions"]) => self.regions(),
            (_, ["kv" | "counters" | "sets", key, ..]) if is_name_key(key) => Response::error(
                400,
                "keys that start with uname: are usernames: use /usernames/{name}",
            ),
            ("GET", ["kv", key]) => self.with_key(key, req, |k| Op::Get { key: k.to_string() }),
            ("PUT", ["kv", key]) => match String::from_utf8(req.body.clone()) {
                Ok(v) if !v.is_empty() && v.len() <= MAX_VALUE_BYTES => {
                    self.with_key(key, req, |k| Op::Put {
                        key: k.to_string(),
                        value: v.clone(),
                    })
                }
                Ok(_) => Response::error(400, "the value must be 1 to 65536 bytes"),
                Err(_) => Response::error(400, "the value must be UTF-8 text"),
            },
            ("GET", ["counters", key]) => self.with_key(key, req, |k| Op::Get {
                key: counter_key(k),
            }),
            ("POST", ["counters", key, "incr"]) => {
                let by = match req.param("by") {
                    None => 1,
                    Some(s) => match s.parse::<i64>() {
                        Ok(v) if v.unsigned_abs() <= 1_000_000_000 => v,
                        _ => return Response::error(400, "by must be an integer from -1e9 to 1e9"),
                    },
                };
                self.with_key(key, req, |k| Op::Incr {
                    key: counter_key(k),
                    by,
                })
            }
            ("GET", ["sets", key]) => self.with_key(key, req, |k| Op::Get { key: set_key(k) }),
            ("POST", ["sets", key, action @ ("add" | "remove")]) => {
                let elem = match req.param("elem") {
                    Some(e) if valid_key(e) => e.to_string(),
                    _ => return Response::error(400, &format!("elem {KEY_RULE}")),
                };
                let add = *action == "add";
                self.with_key(key, req, |k| {
                    if add {
                        Op::SetAdd {
                            key: set_key(k),
                            elem: elem.clone(),
                        }
                    } else {
                        Op::SetRemove {
                            key: set_key(k),
                            elem: elem.clone(),
                        }
                    }
                })
            }
            ("GET", ["usernames", name]) => self.with_key(name, req, |n| Op::Get {
                key: format!("uname:{n}"),
            }),
            ("POST", ["usernames", name]) => {
                let user = match req.param("user") {
                    Some(u) if valid_key(u) => u.to_string(),
                    _ => return Response::error(400, &format!("user {KEY_RULE}")),
                };
                self.with_key(name, req, |n| Op::Claim {
                    name: n.to_string(),
                    user: user.clone(),
                })
            }
            ("POST", ["admin", rest @ ..]) => self.admin(rest, req),
            (_, ["kv", _]) => {
                Response::error(405, "method not allowed").with_header("Allow", "GET, PUT")
            }
            (_, ["usernames", _]) => {
                Response::error(405, "method not allowed").with_header("Allow", "GET, POST")
            }
            (_, ["counters", _] | ["sets", _] | ["health"] | ["metrics"] | ["regions"]) => {
                Response::error(405, "method not allowed").with_header("Allow", "GET")
            }
            (_, ["counters", _, "incr"] | ["sets", _, "add" | "remove"] | ["admin", ..]) => {
                Response::error(405, "method not allowed").with_header("Allow", "POST")
            }
            _ => Response::error(404, "no such endpoint"),
        }
    }

    fn health(&self) -> Response {
        let g = self.geo();
        let up = (0..N).filter(|&r| g.is_up(r)).count();
        let rot = (0..N).filter(|&r| g.router().in_rotation(r)).count();
        Response::json(
            200,
            format!(
                "{{\"status\":\"ok\",\"strategy\":\"{}\",\"regions_up\":{up},\"regions_in_rotation\":{rot}}}",
                g.config().strategy.as_str()
            ),
        )
    }

    fn with_key(&self, key: &str, req: &Request, op: impl Fn(&str) -> Op) -> Response {
        if !valid_key(key) {
            return Response::error(400, &format!("key {KEY_RULE}"));
        }
        let from = match req.param("from") {
            None => 2,
            Some(l) => match location_index(l) {
                Some(i) => i,
                None => {
                    return Response::error(
                        400,
                        &format!("from must be one of {}", LOCATIONS.join(", ")),
                    )
                }
            },
        };
        let pin = match region_param(req, "region") {
            Ok(p) => p,
            Err(e) => return e,
        };
        let token = match req.header("x-session-token") {
            None => None,
            Some(t) if t.len() > 256 => return Response::error(400, "X-Session-Token is too long"),
            Some(t) => match VersionVector::parse(t) {
                Ok(v) => Some(v),
                Err(_) => {
                    return Response::error(
                        400,
                        "X-Session-Token must look like ap-south:3,eu-west:0,us-east:7",
                    )
                }
            },
        };
        let mut r = GeoRequest::new(from, op(key));
        if let Some(t) = token {
            r = r.with_token(t);
        }
        if let Some(p) = pin {
            r = r.pinned(p);
        }
        let res = self.geo().call(r);
        self.record(&res);
        self.answer(key, &res)
    }

    fn record(&self, r: &OpResult) {
        let region = r.region.map_or("none", |x| REGION_NAMES[x]);
        self.metrics
            .requests
            .add(&[r.kind, region, r.outcome.as_str()], 1);
        if r.outcome.answered() || r.outcome == Outcome::Timeout {
            self.metrics.latency[usize::from(!r.is_local())].observe(r.latency_us());
        }
    }

    fn answer(&self, key: &str, res: &OpResult) -> Response {
        let region = res.region.map_or("none", |x| REGION_NAMES[x]);
        let executed = res.executed_at.map_or("none", |x| REGION_NAMES[x]);
        let mut body = format!(
            "{{\"key\":{},\"op\":\"{}\",\"outcome\":\"{}\",\"from\":\"{}\",\"region\":\"{region}\",\"executed_at\":\"{executed}\",\"local\":{},\"forwarded\":{},\"attempts\":{},\"latency_ms\":{},\"session_wait_ms\":{},\"detail\":{},\"token\":\"{}\"",
            json_string(key),
            res.kind,
            res.outcome.as_str(),
            LOCATIONS[res.from],
            res.is_local(),
            res.forwarded,
            res.attempts,
            ms(res.latency_us()),
            ms(res.session_wait_us),
            json_string(res.detail),
            res.token
        );
        if let Some(v) = &res.value {
            let field = if res.kind == "claim" || res.outcome == Outcome::Conflict {
                "owner"
            } else {
                "value"
            };
            body.push_str(&format!(",\"{field}\":{}", json_string(v)));
        }
        let err = match res.outcome {
            Outcome::Unavailable => {
                Some("no region could serve this request now: nothing was done")
            }
            Outcome::Overloaded => {
                Some("the region shed this request (queue full): retry with backoff")
            }
            Outcome::Timeout if res.kind != "get" => {
                Some("timed out: the write may or may not have been applied")
            }
            Outcome::Timeout => Some("timed out"),
            _ => None,
        };
        if let Some(e) = err {
            body.push_str(&format!(",\"error\":\"{e}\""));
        }
        body.push('}');
        let mut resp = Response::json(res.outcome.http_status(), body)
            .with_header("X-From", LOCATIONS[res.from])
            .with_header("X-Region", region)
            .with_header("X-Executed-At", executed)
            .with_header("X-Outcome", res.outcome.as_str())
            .with_header("X-Simulated-Latency-Ms", &ms(res.latency_us()))
            .with_header("X-Session-Token", &res.token.to_string());
        if matches!(res.outcome, Outcome::Unavailable | Outcome::Overloaded) {
            resp = resp.with_header("Retry-After", "1");
        }
        resp
    }

    fn regions(&self) -> Response {
        let g = self.geo();
        let rows: Vec<String> = (0..N)
            .map(|r| {
                let h = g.router().health(r);
                let inbound: Vec<String> = (0..N)
                    .filter(|&p| p != r)
                    .map(|p| {
                        format!(
                            "{{\"from\":\"{}\",\"backlog\":{},\"lag_ms\":{}}}",
                            REGION_NAMES[p],
                            g.backlog(p, r),
                            ms(g.lag_us(p, r))
                        )
                    })
                    .collect();
                format!(
                    "{{\"region\":\"{}\",\"up\":{},\"in_rotation\":{},\"drained\":{},\"ready\":{},\"applied\":\"{}\",\"log_end\":{},\"log_len\":{},\"keys\":{},\"homes\":{},\"inbound\":[{}]}}",
                    REGION_NAMES[r],
                    g.is_up(r),
                    g.router().in_rotation(r),
                    h.drained,
                    g.ready(r),
                    g.applied(r),
                    g.log_end(r),
                    g.log_len(r),
                    g.store(r).len(),
                    g.directory().groups_at(r).len(),
                    inbound.join(",")
                )
            })
            .collect();
        Response::json(
            200,
            format!(
                "{{\"now_ms\":{},\"strategy\":\"{}\",\"partitioned\":{},\"converged\":{},\"divergent_keys\":{},\"regions\":[{}]}}",
                ms(g.now_us()),
                g.config().strategy.as_str(),
                g.net().any_partition(),
                g.converged(),
                g.divergent_keys(),
                rows.join(",")
            ),
        )
    }

    fn admin(&self, rest: &[&str], req: &Request) -> Response {
        let need_region = |name: &str| -> Result<usize, Response> {
            match region_param(req, name) {
                Ok(Some(r)) => Ok(r),
                Ok(None) => Err(Response::error(
                    400,
                    &format!("{name} must be one of {}", REGION_NAMES.join(", ")),
                )),
                Err(e) => Err(e),
            }
        };
        let mut g = self.geo();
        let state = |g: &Geo| {
            let up: Vec<String> = (0..N)
                .filter(|&r| g.is_up(r))
                .map(|r| format!("\"{}\"", REGION_NAMES[r]))
                .collect();
            let rot: Vec<String> = (0..N)
                .filter(|&r| g.router().in_rotation(r))
                .map(|r| format!("\"{}\"", REGION_NAMES[r]))
                .collect();
            format!(
                "\"now_ms\":{},\"up\":[{}],\"in_rotation\":[{}],\"partitioned\":{}",
                ms(g.now_us()),
                up.join(","),
                rot.join(","),
                g.net().any_partition()
            )
        };
        match rest {
            ["crash"] => match need_region("region") {
                Ok(r) if !g.is_up(r) => Response::error(409, "the region is already down"),
                Ok(r) => {
                    let c = g.crash(r);
                    Response::json(
                        200,
                        format!(
                            "{{\"unreplicated_writes\":{},{}}}",
                            c.unreplicated,
                            state(&g)
                        ),
                    )
                }
                Err(e) => e,
            },
            ["recover"] => match need_region("region") {
                Ok(r) if g.is_up(r) => Response::error(409, "the region is already up"),
                Ok(r) => {
                    let (stranded, rpo) = g.stranded(r);
                    g.recover(r);
                    Response::json(
                        200,
                        format!(
                            "{{\"stranded_writes\":{stranded},\"rpo_ms\":{},{}}}",
                            ms(rpo),
                            state(&g)
                        ),
                    )
                }
                Err(e) => e,
            },
            ["partition"] => {
                let (a, b) = match (req.param("isolate"), req.param("a"), req.param("b")) {
                    (Some(i), None, None) => match region_index(i) {
                        Some(r) => (vec![r], (0..N).filter(|&x| x != r).collect()),
                        None => return Response::error(400, "isolate must name a region"),
                    },
                    (None, Some(a), Some(b)) => match (region_list(a), region_list(b)) {
                        (Some(a), Some(b))
                            if !a.is_empty()
                                && !b.is_empty()
                                && a.iter().all(|x| !b.contains(x)) =>
                        {
                            (a, b)
                        }
                        _ => {
                            return Response::error(
                                400,
                                "a and b must be disjoint comma-separated region lists",
                            )
                        }
                    },
                    (None, None, None) => (vec![2], vec![0, 1]),
                    _ => return Response::error(400, "give isolate=REGION, or a=..&b=.."),
                };
                g.partition(&a, &b);
                Response::json(200, format!("{{{}}}", state(&g)))
            }
            ["heal"] => {
                g.heal();
                Response::json(200, format!("{{{}}}", state(&g)))
            }
            [action @ ("drain" | "undrain")] => match need_region("region") {
                Ok(r) => {
                    if *action == "drain" {
                        g.drain(r);
                    } else {
                        g.undrain(r);
                    }
                    Response::json(200, format!("{{{}}}", state(&g)))
                }
                Err(e) => e,
            },
            ["link"] => {
                let (a, b) = match (need_region("a"), need_region("b")) {
                    (Ok(a), Ok(b)) if a != b => (a, b),
                    (Err(e), _) | (_, Err(e)) => return e,
                    _ => return Response::error(400, "a and b must be different regions"),
                };
                // Check both values before changing anything.
                let latency = match req.param("latency_ms").map(str::parse::<u64>) {
                    None => None,
                    Some(Ok(l)) if l <= 10_000 => Some(l * 1000),
                    _ => return Response::error(400, "latency_ms must be 0 to 10000"),
                };
                let loss = match req.param("loss").map(str::parse::<f64>) {
                    None => None,
                    Some(Ok(p)) if (0.0..=1.0).contains(&p) => Some(p),
                    _ => return Response::error(400, "loss must be 0 to 1"),
                };
                if let Some(l) = latency {
                    g.net_mut().set_latency(a, b, l);
                }
                if let Some(p) = loss {
                    g.net_mut().set_loss(a, b, p);
                }
                let l = g.net().link(a, b);
                Response::json(
                    200,
                    format!(
                        "{{\"a\":\"{}\",\"b\":\"{}\",\"one_way_ms\":{},\"loss\":{}}}",
                        REGION_NAMES[a],
                        REGION_NAMES[b],
                        ms(l.base_us),
                        l.loss
                    ),
                )
            }
            ["move"] => {
                let group = match req.param("group") {
                    Some(gr) if valid_key(gr) && is_group(gr) => gr.to_string(),
                    _ => {
                        return Response::error(
                            400,
                            "group must look like user:42 or shard:7 (shard:0 to shard:63)",
                        )
                    }
                };
                let to = match need_region("to") {
                    Ok(t) => t,
                    Err(e) => return e,
                };
                match req.param("mode").unwrap_or("safe") {
                    "safe" => {
                        if let Err(why) = g.start_move(&group, to) {
                            return Response::error(409, why);
                        }
                    }
                    "naive" => g.naive_move(&group, to),
                    _ => return Response::error(400, "mode must be safe or naive"),
                }
                let gr = g.directory().group(&group);
                Response::json(
                    200,
                    format!(
                        "{{\"group\":{},\"home\":\"{}\",\"epoch\":{},\"moving\":{},{}}}",
                        json_string(&group),
                        REGION_NAMES[gr.home],
                        gr.epoch,
                        gr.moving.is_some(),
                        state(&g)
                    ),
                )
            }
            ["anti-entropy"] => match (need_region("a"), need_region("b")) {
                (Ok(a), Ok(b)) if a != b => {
                    if !g.is_up(a) || !g.is_up(b) || !g.net().connected(a, b) {
                        return Response::error(409, "both regions must be up and connected");
                    }
                    let r = g.anti_entropy(a, b);
                    Response::json(
                        200,
                        format!(
                            "{{\"comparisons\":{},\"round_trips\":{},\"buckets\":{},\"keys_sent\":{},\"keys_differing\":{},\"duration_ms\":{},\"divergent_keys\":{},{}}}",
                            r.comparisons,
                            r.round_trips,
                            r.buckets,
                            r.keys_sent,
                            r.keys_differing,
                            ms(r.duration_us),
                            g.divergent_keys(),
                            state(&g)
                        ),
                    )
                }
                (Err(e), _) | (_, Err(e)) => e,
                _ => Response::error(400, "a and b must be different regions"),
            },
            ["clock", "advance"] => match req.param("ms").and_then(|v| v.parse::<u64>().ok()) {
                Some(v) if v <= MAX_ADVANCE_MS => {
                    g.advance(v * 1000);
                    g.take_completed();
                    Response::json(200, format!("{{\"advanced_ms\":{v},{}}}", state(&g)))
                }
                _ => Response::error(400, "ms must be an integer from 0 to 600000"),
            },
            _ => Response::error(404, "no such admin action"),
        }
    }

    /// The metrics in the Prometheus text exposition format.
    pub fn render_metrics(&self) -> String {
        let mut out = String::new();
        self.metrics.requests.render_into(
            &mut out,
            "geo_requests_total",
            "Requests by op, the region that answered (none if no region did) and outcome (ok, not_found, conflict, unavailable, timeout, overloaded).",
        );
        render_histograms(
            &mut out,
            "geo_request_latency_seconds",
            "Simulated (virtual clock) latency: local = served by the client's nearest region on the first try, remote = anything that crossed regions.",
            "scope",
            &[
                ("local", &self.metrics.latency[0]),
                ("remote", &self.metrics.latency[1]),
            ],
            1e6,
        );
        {
            let g = self.geo();
            let s = g.stats();
            let up = LabeledGauge::new(&["region"]);
            let rot = LabeledGauge::new(&["region"]);
            let ready = LabeledGauge::new(&["region"]);
            let drift = LabeledGauge::new(&["region"]);
            let served = LabeledCounter::new(&["region"]);
            for r in 0..N {
                up.set(&[REGION_NAMES[r]], i64::from(g.is_up(r)));
                rot.set(&[REGION_NAMES[r]], i64::from(g.router().in_rotation(r)));
                ready.set(&[REGION_NAMES[r]], i64::from(g.ready(r)));
                drift.set(&[REGION_NAMES[r]], g.clock_drift_us(r) as i64);
                served.add(&[REGION_NAMES[r]], s.served[r]);
            }
            up.render_into(&mut out, "geo_region_up", "1 if the region is running.");
            rot.render_into(
                &mut out,
                "geo_region_in_rotation",
                "1 if the router sends clients to the region (healthy and not drained).",
            );
            ready.render_into(
                &mut out,
                "geo_region_ready",
                "1 if the region has applied (nearly) everything its reachable peers wrote and, after a crash, has reached every running peer (the failback gate).",
            );
            drift.render_into(
                &mut out,
                "geo_hlc_drift_microseconds",
                "How far the hybrid logical clock runs ahead of the region's own wall clock.",
            );
            served.render_into(
                &mut out,
                "geo_region_served_total",
                "Requests answered per region the client reached (a forwarded one counts here, not at its home; shed ones do not count).",
            );
            let backlog = LabeledGauge::new(&["from", "to"]);
            let lag = LabeledGauge::new(&["from", "to"]);
            let bytes = LabeledCounter::new(&["from", "to"]);
            for a in 0..N {
                for b in 0..N {
                    if a == b {
                        continue;
                    }
                    let l = [REGION_NAMES[a], REGION_NAMES[b]];
                    backlog.set(&l, g.backlog(a, b) as i64);
                    lag.set(&l, (g.lag_us(a, b) / 1000) as i64);
                    bytes.add(&l, g.net().bytes[a][b]);
                }
            }
            backlog.render_into(
                &mut out,
                "geo_replication_backlog_entries",
                "Writes of region `from` that region `to` has not applied yet.",
            );
            lag.render_into(
                &mut out,
                "geo_replication_lag_milliseconds",
                "Age of the oldest write of `from` that `to` has not applied (0 when caught up): alert on this.",
            );
            bytes.render_into(
                &mut out,
                "geo_cross_region_bytes_total",
                "Bytes sent between regions (what the cloud bill counts).",
            );
            s.lag.render(
                &mut out,
                "geo_replication_apply_lag_seconds",
                "Commit-to-apply time of every replicated write.",
                1e6,
            );
            for (name, help, v) in [
                ("geo_replication_batches_total", "Replication messages sent.", s.repl_batches),
                ("geo_replication_entries_total", "Entries shipped, resends included.", s.repl_entries),
                ("geo_replication_retransmits_total", "Entries resent after a retransmit timeout.", s.retransmits),
                ("geo_lww_discards_total", "Last-writer-wins merges that threw a different concurrent register value away (silent lost updates; CRDT counters and sets never add to it).", s.lww_discards),
                ("geo_fenced_writes_total", "Replicated writes discarded because a failover fenced them out.", s.fenced),
                ("geo_forwards_total", "Requests forwarded to another region (home region, uniqueness, session).", s.forwards),
                ("geo_forward_timeouts_total", "Forwards that timed out.", s.forward_timeouts),
                ("geo_session_waits_total", "Reads that waited for replication to satisfy a session token.", s.session_waits),
                ("geo_session_forwards_total", "Reads forwarded because the session wait ran out.", s.session_forwards),
                ("geo_failover_void_writes_total", "Writes a home failover voided because no other region had received them (data loss).", s.failovers.iter().map(|f| f.void_writes).sum()),
                ("geo_replayed_writes_total", "Retries answered from memory: the home had already executed the write.", s.replayed),
                ("geo_home_moves_cancelled_total", "Home moves given up because they did not finish in time.", s.moves_cancelled),
                ("geo_client_retries_total", "Client retries (connection failure or retryable refusal).", s.client_retries),
                ("geo_connect_failures_total", "Attempts that found their region down.", s.connect_failures),
                ("geo_shed_total", "Requests shed by a full queue.", s.shed),
                ("geo_anti_entropy_runs_total", "Merkle-tree anti-entropy exchanges.", s.ae_runs),
                ("geo_anti_entropy_keys_total", "Records sent by anti-entropy.", s.ae_total.keys_sent),
                ("geo_region_crashes_total", "Region crashes.", s.crashes.len() as u64),
                ("geo_home_failovers_total", "Home-strategy failovers.", s.failovers.len() as u64),
                ("geo_router_probes_total", "Health probes sent.", g.router().probes),
            ] {
                render_scalar(&mut out, name, help, "counter", v as i64);
            }
            for (name, help, v) in [
                (
                    "geo_partitioned",
                    "1 while some link is cut.",
                    i64::from(g.net().any_partition()),
                ),
                (
                    "geo_divergent_keys",
                    "Keys whose records differ between any two regions.",
                    g.divergent_keys() as i64,
                ),
                (
                    "geo_virtual_clock_milliseconds",
                    "The regions' virtual clock.",
                    (g.now_us() / 1000) as i64,
                ),
            ] {
                render_scalar(&mut out, name, help, "gauge", v);
            }
        }
        self.metrics.http.render_into(
            &mut out,
            "geo_http_requests_total",
            "HTTP requests by endpoint and status.",
        );
        self.metrics.http_latency_us.render(
            &mut out,
            "geo_http_request_duration_seconds",
            "Wall-clock time to handle one HTTP request.",
            1e6,
        );
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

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

    fn req(method: &str, path: &str, body: &str) -> Request {
        req_h(method, path, body, &[])
    }

    fn header<'a>(r: &'a Response, name: &str) -> Option<&'a str> {
        r.headers
            .iter()
            .find(|(k, _)| k == name)
            .map(|(_, v)| v.as_str())
    }

    #[test]
    fn writes_are_local_and_reads_elsewhere_need_the_token() {
        let s = GeoService::default_service();
        let w = s.handle(&req("PUT", "/kv/user:1:bio?from=europe", "hello"));
        assert_eq!(w.status, 200, "{}", w.body);
        assert_eq!(header(&w, "X-Region"), Some("eu-west"));
        assert!(w.body.contains("\"local\":true"), "{}", w.body);
        let tok = header(&w, "X-Session-Token").expect("token").to_string();
        assert_eq!(tok, "ap-south:0,eu-west:1,us-east:0");
        // Same instant, from the us: without the token the write has not
        // arrived yet; with it the read waits for replication.
        let plain = s.handle(&req("GET", "/kv/user:1:bio?from=us", ""));
        assert_eq!(plain.status, 404, "{}", plain.body);
        let r = s.handle(&req_h(
            "GET",
            "/kv/user:1:bio?from=us",
            "",
            &[("X-Session-Token", &tok)],
        ));
        assert_eq!(r.status, 200, "{}", r.body);
        assert!(r.body.contains("\"value\":\"hello\""), "{}", r.body);
        let m = s.render_metrics();
        assert!(
            m.contains("geo_requests_total{op=\"put\",region=\"eu-west\",outcome=\"ok\"} 1\n"),
            "{m}"
        );
        assert!(m.contains("geo_session_waits_total 1\n"), "{m}");
    }

    #[test]
    fn counters_sets_and_usernames() {
        let s = GeoService::default_service();
        for from in ["india", "europe", "us"] {
            let r = s.handle(&req(
                "POST",
                &format!("/counters/post:1/incr?from={from}&by=2"),
                "",
            ));
            assert_eq!(r.status, 200, "{}", r.body);
        }
        s.handle(&req("POST", "/admin/clock/advance?ms=500", ""));
        let r = s.handle(&req("GET", "/counters/post:1?from=india", ""));
        assert!(r.body.contains("\"value\":\"6\""), "{}", r.body);
        s.handle(&req("POST", "/sets/tags/add?elem=a&from=us", ""));
        s.handle(&req("POST", "/sets/tags/add?elem=b&from=india", ""));
        s.handle(&req("POST", "/admin/clock/advance?ms=500", ""));
        let r = s.handle(&req("GET", "/sets/tags?from=europe", ""));
        assert!(r.body.contains("\"value\":\"a,b\""), "{}", r.body);
        let r = s.handle(&req("POST", "/usernames/neo?user=u1&from=india", ""));
        assert_eq!(r.status, 200, "{}", r.body);
        let r = s.handle(&req("POST", "/usernames/neo?user=u2&from=us", ""));
        assert_eq!(r.status, 409, "{}", r.body);
        assert!(r.body.contains("\"owner\":\"u1\""), "{}", r.body);
    }

    #[test]
    fn a_crash_moves_clients_after_a_connect_timeout() {
        let s = GeoService::default_service();
        s.handle(&req("POST", "/admin/crash?region=us-east", ""));
        let r = s.handle(&req("PUT", "/kv/k?from=us", "v"));
        assert_eq!(r.status, 200, "{}", r.body);
        assert_eq!(header(&r, "X-Region"), Some("eu-west"));
        assert!(r.body.contains("\"attempts\":2"), "{}", r.body);
        s.handle(&req("POST", "/admin/clock/advance?ms=5000", ""));
        let r = s.handle(&req("GET", "/kv/k?from=us", ""));
        assert!(r.body.contains("\"attempts\":1"), "{}", r.body);
        let h = s.handle(&req("GET", "/health", ""));
        assert!(h.body.contains("\"regions_up\":2"), "{}", h.body);
        let m = s.render_metrics();
        assert!(m.contains("geo_region_up{region=\"us-east\"} 0\n"), "{m}");
        assert!(
            m.contains("geo_region_in_rotation{region=\"us-east\"} 0\n"),
            "{m}"
        );
    }

    #[test]
    fn bad_requests() {
        let s = GeoService::default_service();
        for (m, p, b, code) in [
            ("GET", "/kv/a%2Fb", "", 400),
            ("GET", "/kv/k?from=mars", "", 400),
            ("GET", "/kv/k?region=mars", "", 400),
            ("PUT", "/kv/k", "", 400),
            ("DELETE", "/kv/k", "", 405),
            ("POST", "/counters/k/incr?by=x", "", 400),
            ("GET", "/counters/k/incr", "", 405),
            ("POST", "/sets/k/add", "", 400),
            ("POST", "/usernames/n", "", 400),
            ("POST", "/health", "", 405),
            ("GET", "/admin/heal", "", 405),
            ("POST", "/admin/nothing", "", 404),
            ("POST", "/admin/crash?region=q", "", 400),
            ("POST", "/admin/partition?a=us-east&b=us-east", "", 400),
            ("POST", "/admin/move?group=x&to=eu-west", "", 400),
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
    fn labels_and_keys_are_bounded() {
        assert_eq!(endpoint("/kv/1"), "kv");
        assert_eq!(endpoint("/random/junk"), "other");
        assert!(valid_key("user:42:profile"));
        assert!(!valid_key(""));
        assert!(!valid_key("a/b"));
        assert!(!valid_key("a,b"));
    }
}
