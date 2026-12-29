//! The building as an HTTP service: one group of cars on a virtual clock,
//! a primary and a standby controller sharing a lease, and the API a
//! lobby kiosk, the hall buttons, a building management system and an
//! operator would use.
//!
//! | Method and path | Answer |
//! |---|---|
//! | `GET /health` | `{"status":"ok"}` |
//! | `POST /v1/destination-requests` `{"from":0,"to":17}` (optional `mass_kg`, 20 to 250, default 75; header `Idempotency-Key`) | `202 {"id","car",...}`; a retry with the same key returns the same request (`200`, `"duplicate":true`); the same key with another body is `409` |
//! | `GET /v1/destination-requests/{id}` | `waiting`, `assigned`, `riding`, `delivered` (with wait and journey) or `evacuated` |
//! | `POST /v1/hall-calls` `{"floor":5,"direction":"down"}` | `202 {"new":true}` (pressing a lit button again is `"new":false`) |
//! | `POST /v1/cars/{car}/car-calls` `{"floor":12}` | `202`, or `409` when the car cannot take it |
//! | `GET /v1/cars/{car}` | state, floor, load, doors, stops |
//! | `GET /v1/status` | clock, mode, controllers, every car, totals |
//! | `POST /v1/admin/cars/{car}/breakdown`, `/repair`, `/sensor-fault?drift_mm_per_m=5` | operator actions |
//! | `POST /v1/admin/fire` `{"floor":12}`, `POST /v1/admin/fire/reset` | fire recall |
//! | `POST /v1/admin/power` `{"on":false}` | mains lost or back |
//! | `POST /v1/admin/controllers/{ctl-a,ctl-b}/crash`, `/restart` | kill a controller process |
//! | `POST /v1/admin/clock` `{"speed":10}`, `POST /v1/admin/clock/advance` `{"seconds":30}` | virtual clock |
//! | `GET /metrics` | Prometheus text |
//!
//! One mutex guards the building. The clock thread steps it at `speed`
//! virtual seconds per real second (0 stops the clock; tests then move it
//! with `/v1/admin/clock/advance`, which makes them deterministic). Every
//! response carries `X-Request-Id`; every request writes one JSON log
//! line with it, and so do deliveries, failovers and operator actions.
//!
//! There is no login: whoever reaches the port can use the admin paths too.
//! Requests live in memory only, and finished ones are forgotten after a day
//! of virtual time ([`ServiceConfig::keep_finished_s`]).
//!
//! Author: Animesh Kumar Dubey

use crate::car::{car_name, parse_car, CarState, Dir, FaultKind, Floor};
use crate::dispatch::DestinationDispatch;
use crate::election::ControllerPair;
use crate::http::{json_string, Handler, Refuse, Request, Response};
use crate::metrics::{render_scalar, Histogram, LabeledCounter, LabeledGauge, LogBuffer, LogLine};
use crate::sim::{Mode, PaxState, Sim, SimConfig};
use std::collections::{BTreeMap, VecDeque};
use std::fmt::Write as _;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

/// Settings for [`Service::new`].
#[derive(Debug, Clone)]
pub struct ServiceConfig {
    /// The building.
    pub sim: SimConfig,
    /// Virtual seconds per real second (0: clock stopped).
    pub speed: f64,
    /// Controller lease time to live, virtual s.
    pub ttl_s: f64,
    /// Controller renewal period, virtual s.
    pub renew_s: f64,
    /// How long a finished destination request and its idempotency key are
    /// kept, virtual s (and never more than [`KEEP_FINISHED`] of them).
    pub keep_finished_s: f64,
}

impl Default for ServiceConfig {
    fn default() -> Self {
        ServiceConfig {
            sim: SimConfig::default(),
            speed: 10.0,
            ttl_s: 3.0,
            renew_s: 1.0,
            keep_finished_s: 86_400.0,
        }
    }
}

/// The service's metrics.
pub struct ServiceMetrics {
    /// HTTP requests by endpoint and status.
    pub requests: LabeledCounter,
    /// HTTP latency, microseconds.
    pub latency_us: Histogram,
    /// Destination requests by result (`new`, `duplicate`, `conflict`,
    /// `rejected`).
    pub destination_requests: LabeledCounter,
    /// Passengers delivered (API requests).
    pub delivered: AtomicU64,
    /// Wait of delivered API passengers, virtual ms.
    pub wait_ms: Histogram,
    /// Journey (arrival at the hall to arrival at the floor), virtual ms.
    pub journey_ms: Histogram,
    /// Per car: state as a number (index in [`CarState::ALL`]).
    pub car_state: LabeledGauge,
}

/// One destination request made through the API.
#[derive(Debug, Clone)]
struct ApiRequest {
    id: String,
    pid: usize,
    from: Floor,
    to: Floor,
    delivered: bool,
    key: Option<String>,
    /// Last car seen assigned or carrying them.
    car: Option<usize>,
}

struct State {
    sim: Sim,
    pair: ControllerPair,
    speed: f64,
    /// Virtual time the clock thread is heading for.
    target_s: f64,
    /// Requests by number: every one still open, and the finished ones kept.
    requests: BTreeMap<u64, ApiRequest>,
    /// Requests ever made; the number of the last one.
    made: u64,
    /// Requests ever delivered.
    delivered: u64,
    /// Idempotency key -> (request number, body fingerprint).
    by_key: BTreeMap<String, (u64, Body)>,
    pending: Vec<u64>,
    /// Finished requests, oldest first: (when, number).
    finished: VecDeque<(f64, u64)>,
    keep_finished_s: f64,
    violations_logged: usize,
}

/// What an idempotency key belongs to: from, to and the mass in grams.
type Body = (Floor, Floor, u64);

fn dr_id(n: u64) -> String {
    format!("dr-{n:06}")
}

/// The service.
pub struct Service {
    state: Mutex<State>,
    metrics: ServiceMetrics,
    next_request: AtomicU64,
    logs: LogBuffer,
    log_to_stderr: AtomicBool,
    stop: AtomicBool,
}

/// Lines kept by [`Service::recent_logs`].
pub const LOG_LINES_KEPT: usize = 4096;
/// Most finished destination requests kept (the oldest go first).
pub const KEEP_FINISHED: usize = 50_000;
/// Most destination requests open at once; more get a 503. Everybody without
/// a car is tried again once a second, so a longer queue would cost more
/// than the clock (at its default 10x) has time for.
pub const MAX_PENDING: usize = 2_000;
/// Largest encoder drift the operator may inject, mm per m. With a larger
/// one a car could run past the last floor before any sensor sees it.
pub const MAX_DRIFT_MM_PER_M: f64 = 10.0;
/// Longest request path written to the log, characters.
const LOG_PATH_CHARS: usize = 200;

const ENDPOINTS: [&str; 9] = [
    "health",
    "metrics",
    "destination-requests",
    "hall-calls",
    "cars",
    "status",
    "admin",
    "clock",
    "other",
];

fn endpoint(path: &str) -> &'static str {
    let parts: Vec<&str> = path.trim_matches('/').split('/').collect();
    let key = match parts.as_slice() {
        ["v1", "admin", ..] => "admin",
        ["v1", x, ..] => x,
        [x, ..] => x,
        _ => "other",
    };
    ENDPOINTS
        .iter()
        .find(|e| **e == key)
        .copied()
        .unwrap_or("other")
}

fn sane_id(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 64
        && s.bytes()
            .all(|b| b.is_ascii_alphanumeric() || b"-_.:".contains(&b))
}

fn wall_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

/// A value in a flat JSON object.
#[derive(Debug, Clone, PartialEq)]
pub enum JsonValue {
    /// A number.
    Num(f64),
    /// A string.
    Str(String),
    /// `true` or `false`.
    Bool(bool),
    /// `null`.
    Null,
}

/// Parse a flat JSON object (`{"a":1,"b":"x","c":true}`); nested values
/// are refused. Enough for this API, and it keeps the crate free of
/// dependencies.
pub fn parse_flat_json(body: &str) -> Result<BTreeMap<String, JsonValue>, String> {
    let s = body.trim();
    let mut out = BTreeMap::new();
    if s.is_empty() {
        return Ok(out);
    }
    let b = s.as_bytes();
    if b[0] != b'{' || b[b.len() - 1] != b'}' {
        return Err("body must be a JSON object".into());
    }
    let mut i = 1;
    let skip = |i: &mut usize| {
        while *i < b.len() && (b[*i] as char).is_ascii_whitespace() {
            *i += 1;
        }
    };
    let string = |i: &mut usize| -> Result<String, String> {
        if b.get(*i) != Some(&b'"') {
            return Err("expected a string".into());
        }
        *i += 1;
        let mut v = String::new();
        while *i < b.len() {
            match b[*i] {
                b'"' => {
                    *i += 1;
                    return Ok(v);
                }
                b'\\' => {
                    let e = *b.get(*i + 1).ok_or("bad escape")?;
                    v.push(match e {
                        b'n' => '\n',
                        b't' => '\t',
                        b'"' | b'\\' | b'/' => e as char,
                        _ => return Err("unsupported escape".into()),
                    });
                    *i += 2;
                }
                _ => {
                    let rest = &s[*i..];
                    let c = rest.chars().next().ok_or("bad string")?;
                    v.push(c);
                    *i += c.len_utf8();
                }
            }
        }
        Err("unterminated string".into())
    };
    skip(&mut i);
    if b[i] == b'}' {
        return Ok(out);
    }
    loop {
        skip(&mut i);
        let key = string(&mut i)?;
        skip(&mut i);
        if b.get(i) != Some(&b':') {
            return Err("expected ':'".into());
        }
        i += 1;
        skip(&mut i);
        let v = match b.get(i) {
            Some(b'"') => JsonValue::Str(string(&mut i)?),
            Some(b't') if s[i..].starts_with("true") => {
                i += 4;
                JsonValue::Bool(true)
            }
            Some(b'f') if s[i..].starts_with("false") => {
                i += 5;
                JsonValue::Bool(false)
            }
            Some(b'n') if s[i..].starts_with("null") => {
                i += 4;
                JsonValue::Null
            }
            Some(c) if c.is_ascii_digit() || *c == b'-' => {
                let start = i;
                while i < b.len() && (b[i].is_ascii_digit() || b"+-.eE".contains(&b[i])) {
                    i += 1;
                }
                JsonValue::Num(s[start..i].parse().map_err(|_| "bad number")?)
            }
            _ => return Err("unsupported value (nested values are not accepted)".into()),
        };
        out.insert(key, v);
        skip(&mut i);
        match b.get(i) {
            Some(b',') => i += 1,
            Some(b'}') if i == b.len() - 1 => return Ok(out),
            _ => return Err("expected ',' or '}'".into()),
        }
    }
}

type Fields = BTreeMap<String, JsonValue>;

fn num(f: &Fields, k: &str) -> Option<f64> {
    match f.get(k) {
        Some(JsonValue::Num(n)) => Some(*n),
        _ => None,
    }
}

fn floor_field(f: &Fields, k: &str, floors: Floor) -> Result<Floor, Response> {
    match num(f, k) {
        Some(n) if n.fract() == 0.0 && n >= 0.0 && n < floors as f64 => Ok(n as Floor),
        Some(_) => Err(Response::error(
            400,
            &format!("{k} must be a floor from 0 to {}", floors - 1),
        )),
        None => Err(Response::error(400, &format!("missing number field {k}"))),
    }
}

fn opt_json<T: std::fmt::Display>(v: Option<T>) -> String {
    v.map_or("null".to_string(), |x| x.to_string())
}

impl Service {
    /// Build the service: the building, idle at the lobby, and the two
    /// controllers.
    pub fn new(cfg: ServiceConfig) -> Self {
        let mut sim = Sim::new(
            cfg.sim.clone(),
            Box::new(DestinationDispatch::default()),
            Vec::new(),
        );
        sim.leader_token = None;
        Service {
            state: Mutex::new(State {
                sim,
                pair: ControllerPair::new(cfg.ttl_s, cfg.renew_s),
                speed: cfg.speed,
                target_s: 0.0,
                requests: BTreeMap::new(),
                made: 0,
                delivered: 0,
                by_key: BTreeMap::new(),
                pending: Vec::new(),
                finished: VecDeque::new(),
                keep_finished_s: cfg.keep_finished_s,
                violations_logged: 0,
            }),
            metrics: ServiceMetrics {
                requests: LabeledCounter::new(&["endpoint", "status"]),
                latency_us: Histogram::latency_us(),
                destination_requests: LabeledCounter::new(&["result"]),
                delivered: AtomicU64::new(0),
                wait_ms: Histogram::new(vec![
                    5_000, 10_000, 20_000, 30_000, 45_000, 60_000, 90_000, 120_000, 180_000,
                    300_000, 600_000,
                ]),
                journey_ms: Histogram::new(vec![
                    10_000, 20_000, 30_000, 45_000, 60_000, 90_000, 120_000, 180_000, 300_000,
                    600_000,
                ]),
                car_state: LabeledGauge::new(&["car"]),
            },
            next_request: AtomicU64::new(1),
            logs: LogBuffer::new(LOG_LINES_KEPT),
            log_to_stderr: AtomicBool::new(false),
            stop: AtomicBool::new(false),
        }
    }

    fn lock(&self) -> MutexGuard<'_, State> {
        self.state.lock().unwrap_or_else(|p| p.into_inner())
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

    /// One step of virtual time: controllers' lease timers, then the
    /// building, then deliveries, then what is old enough to forget.
    fn step(&self, st: &mut State) {
        let now = st.sim.now();
        if let Some((name, token)) = st.pair.tick(now) {
            let cars = st.sim.announce_token(token);
            self.emit(
                LogLine::new(
                    wall_ms(),
                    if token > 1 { "warn" } else { "info" },
                    "controller took the lease",
                )
                .str("controller", name)
                .num("fencing_token", token)
                .num("cars_told", cars as u64)
                .num("virtual_ms", (now * 1000.0) as u64)
                .finish(),
            );
        }
        st.sim.leader_token = st.pair.acting(now).map(|(_, t)| t);
        st.sim.step();
        let State {
            sim,
            requests,
            pending,
            finished,
            delivered,
            by_key,
            keep_finished_s,
            violations_logged,
            ..
        } = st;
        // A broken safety rule is an alarm, not only a counter.
        while let Some(text) = sim.stats.first_violations.get(*violations_logged) {
            *violations_logged += 1;
            self.emit(
                LogLine::new(wall_ms(), "error", "safety invariant violated")
                    .str("violation", text)
                    .finish(),
            );
        }
        // The histograms below hold these numbers; the lists would grow for
        // as long as the service runs.
        sim.stats.waits.clear();
        sim.stats.journeys.clear();
        let after = sim.now();
        pending.retain(|&k| {
            let Some(r) = requests.get_mut(&k) else {
                return false;
            };
            let p = &sim.pax[r.pid];
            if p.car.is_some() {
                r.car = p.car;
            }
            match (p.state, p.done_s) {
                (PaxState::Delivered, Some(done)) => {
                    r.delivered = true;
                    *delivered += 1;
                    finished.push_back((after, k));
                    let wait = p.wait_s;
                    let journey = done - p.arrive_s;
                    self.metrics.delivered.fetch_add(1, Ordering::Relaxed);
                    self.metrics.wait_ms.observe((wait * 1000.0).round() as u64);
                    self.metrics
                        .journey_ms
                        .observe((journey * 1000.0).round() as u64);
                    self.emit(
                        LogLine::new(wall_ms(), "info", "passenger delivered")
                            .str("destination_request", &r.id)
                            .num("from", r.from as u64)
                            .num("to", r.to as u64)
                            .num("wait_ms", (wait * 1000.0).round() as u64)
                            .num("journey_ms", (journey * 1000.0).round() as u64)
                            .finish(),
                    );
                    false
                }
                (PaxState::Evacuated, _) => {
                    finished.push_back((after, k));
                    false
                }
                _ => true,
            }
        });
        while let Some(&(at, k)) = finished.front() {
            if finished.len() <= KEEP_FINISHED && after - at < *keep_finished_s {
                break;
            }
            finished.pop_front();
            if let Some(r) = requests.remove(&k) {
                sim.forget_pax(r.pid);
                if let Some(key) = r.key {
                    by_key.remove(&key);
                }
            }
        }
    }

    /// Advance the virtual clock by `seconds` now (used by tests and the
    /// clock endpoint).
    pub fn advance(&self, seconds: f64) {
        let mut st = self.lock();
        let end = st.sim.now() + seconds;
        while st.sim.now() + 1e-9 < end {
            self.step(&mut st);
        }
        st.target_s = st.target_s.max(st.sim.now());
    }

    /// Start the clock thread. Stops when [`Service::stop`] is called.
    pub fn spawn_clock(self: &Arc<Self>) -> JoinHandle<()> {
        let me = self.clone();
        thread::spawn(move || {
            let mut last = Instant::now();
            while !me.stop.load(Ordering::Relaxed) {
                thread::sleep(Duration::from_millis(5));
                let now = Instant::now();
                let real = now.duration_since(last).as_secs_f64();
                last = now;
                let mut st = me.lock();
                if st.speed <= 0.0 {
                    st.target_s = st.sim.now();
                    continue;
                }
                st.target_s += real * st.speed;
                // Never hold the lock for more than 200 steps at a time.
                let mut budget = 200;
                while st.sim.now() + 1e-9 < st.target_s && budget > 0 {
                    me.step(&mut st);
                    budget -= 1;
                }
            }
        })
    }

    /// Ask the clock thread to stop.
    pub fn stop(&self) {
        self.stop.store(true, Ordering::Relaxed);
    }

    /// The HTTP handler.
    pub fn handler(self: Arc<Self>) -> Handler {
        Arc::new(move |req: &Request| self.handle(req))
    }

    /// The answers for connections that never became a request: they carry
    /// an `X-Request-Id`, are counted and are logged like any other.
    pub fn refuser(self: Arc<Self>) -> Refuse {
        Arc::new(move |status, why| self.refused(status, why))
    }

    fn new_request_id(&self) -> String {
        format!(
            "req-{:06}",
            self.next_request.fetch_add(1, Ordering::Relaxed)
        )
    }

    fn refused(&self, status: u16, why: &str) -> Response {
        let id = self.new_request_id();
        self.metrics
            .requests
            .add(&["other", &status.to_string()], 1);
        self.emit(
            LogLine::new(
                wall_ms(),
                if status == 500 { "error" } else { "warn" },
                "request refused",
            )
            .str("request_id", &id)
            .str("reason", why)
            .num("status", status as u64)
            .finish(),
        );
        Response::error(status, why).with_header("X-Request-Id", &id)
    }

    /// Serve one request: route it, then count, time and log it.
    pub fn handle(&self, req: &Request) -> Response {
        let t0 = Instant::now();
        let id = match req.header("x-request-id") {
            Some(v) if sane_id(v) => v.to_string(),
            _ => self.new_request_id(),
        };
        let resp = self.route(req, &id).with_header("X-Request-Id", &id);
        let us = t0.elapsed().as_micros() as u64;
        self.metrics.latency_us.observe(us);
        self.metrics
            .requests
            .add(&[endpoint(&req.path), &resp.status.to_string()], 1);
        let level = match resp.status {
            409 | 503 => "warn",
            500.. => "error",
            _ => "info",
        };
        self.emit(
            LogLine::new(wall_ms(), level, "request")
                .str("request_id", &id)
                .str("method", &req.method)
                .str(
                    "path",
                    &req.path.chars().take(LOG_PATH_CHARS).collect::<String>(),
                )
                .num("status", resp.status as u64)
                .num("duration_us", us)
                .finish(),
        );
        resp
    }

    fn route(&self, req: &Request, request_id: &str) -> Response {
        let parts: Vec<&str> = req.path.trim_matches('/').split('/').collect();
        let body = String::from_utf8_lossy(&req.body);
        let fields = match parse_flat_json(&body) {
            Ok(f) => f,
            Err(e) if req.method == "POST" => return Response::error(400, &e),
            Err(_) => Fields::new(),
        };
        match (req.method.as_str(), parts.as_slice()) {
            ("GET", ["health"]) => Response::json(200, "{\"status\":\"ok\"}".into()),
            ("GET", ["metrics"]) => {
                Response::text(200, "text/plain; version=0.0.4", self.render_metrics())
            }
            ("POST", ["v1", "destination-requests"]) => {
                self.destination_request(req, &fields, request_id)
            }
            ("GET", ["v1", "destination-requests", id]) => self.get_request(id),
            ("POST", ["v1", "hall-calls"]) => self.hall_call(&fields),
            ("POST", ["v1", "cars", car, "car-calls"]) => self.car_call(car, &fields),
            ("GET", ["v1", "cars", car]) => match self.car_json(car) {
                Some(j) => Response::json(200, j),
                None => Response::error(404, "no such car"),
            },
            ("GET", ["v1", "status"]) => Response::json(200, self.status_json()),
            ("POST", ["v1", "admin", rest @ ..]) => self.admin(rest, req, &fields),
            // The path is right, the method is not.
            (
                _,
                ["health"]
                | ["metrics"]
                | ["v1", "status" | "hall-calls" | "destination-requests"]
                | ["v1", "destination-requests", _]
                | ["v1", "cars", _]
                | ["v1", "cars", _, "car-calls"]
                | ["v1", "admin", ..],
            ) => Response::error(405, "method not allowed"),
            _ => Response::error(404, "not found"),
        }
    }

    fn destination_request(&self, req: &Request, f: &Fields, request_id: &str) -> Response {
        let mut st = self.lock();
        let floors = st.sim.cfg.floors;
        let (from, to) = match (floor_field(f, "from", floors), floor_field(f, "to", floors)) {
            (Ok(a), Ok(b)) => (a, b),
            (Err(r), _) | (_, Err(r)) => {
                self.metrics.destination_requests.add(&["rejected"], 1);
                return r;
            }
        };
        if from == to {
            self.metrics.destination_requests.add(&["rejected"], 1);
            return Response::error(400, "from and to must differ");
        }
        let mass = match f.get("mass_kg") {
            None => 75.0,
            Some(JsonValue::Num(m)) if (20.0..=250.0).contains(m) => *m,
            Some(_) => {
                self.metrics.destination_requests.add(&["rejected"], 1);
                return Response::error(400, "mass_kg must be a number from 20 to 250");
            }
        };
        let body: Body = (from, to, (mass * 1000.0).round() as u64);
        let key = req.header("idempotency-key").map(str::to_string);
        if let Some(k) = &key {
            if !sane_id(k) {
                self.metrics.destination_requests.add(&["rejected"], 1);
                return Response::error(400, "Idempotency-Key must be 1 to 64 of [A-Za-z0-9-_.:]");
            }
            if let Some(&(n, first)) = st.by_key.get(k) {
                if first != body {
                    self.metrics.destination_requests.add(&["conflict"], 1);
                    return Response::error(409, "Idempotency-Key reused with a different request");
                }
                self.metrics.destination_requests.add(&["duplicate"], 1);
                return Response::json(200, self.request_json(&st, &st.requests[&n], true));
            }
        }
        if st.sim.mode_name() == "fire" {
            self.metrics.destination_requests.add(&["rejected"], 1);
            return Response::error(503, "fire recall: lifts are out of service, use the stairs");
        }
        if st.pending.len() >= MAX_PENDING {
            self.metrics.destination_requests.add(&["rejected"], 1);
            return Response::error(503, "too many people are waiting, try again later");
        }
        let pid = st.sim.add_pax(from, to, mass, true);
        st.sim.dispatch_now();
        st.made += 1;
        let n = st.made;
        let id = dr_id(n);
        let r = ApiRequest {
            id: id.clone(),
            pid,
            from,
            to,
            delivered: false,
            key: key.clone(),
            car: st.sim.pax[pid].car,
        };
        let answer = self.request_json(&st, &r, false);
        st.requests.insert(n, r);
        if let Some(k) = key {
            st.by_key.insert(k, (n, body));
        }
        st.pending.push(n);
        self.metrics.destination_requests.add(&["new"], 1);
        let car = st.sim.pax[pid].car.map(car_name);
        self.emit(
            LogLine::new(wall_ms(), "info", "destination request")
                .str("request_id", request_id)
                .str("destination_request", &id)
                .num("from", from as u64)
                .num("to", to as u64)
                .str("car", car.as_deref().unwrap_or("-"))
                .finish(),
        );
        Response::json(202, answer)
    }

    fn request_json(&self, st: &State, r: &ApiRequest, duplicate: bool) -> String {
        let p = &st.sim.pax[r.pid];
        let status = match p.state {
            PaxState::Waiting if p.car.is_some() => "assigned",
            PaxState::Waiting => "waiting",
            PaxState::Riding => "riding",
            PaxState::Delivered => "delivered",
            PaxState::Evacuated => "evacuated",
        };
        // Somebody let out of a broken car waits again: their clock runs on.
        let wait = if p.state == PaxState::Waiting {
            p.wait_s + st.sim.now() - p.leg_since
        } else {
            p.wait_s
        };
        format!(
            "{{\"id\":{},\"from\":{},\"to\":{},\"status\":\"{status}\",\"car\":{},\"wait_s\":{:.1},\"journey_s\":{},\"duplicate\":{duplicate}}}",
            json_string(&r.id),
            r.from,
            r.to,
            p.car.or(r.car).map_or("null".into(), |c| json_string(&car_name(c))),
            wait,
            opt_json(p.done_s.map(|d| format!("{:.1}", d - p.arrive_s))),
        )
    }

    fn get_request(&self, id: &str) -> Response {
        let st = self.lock();
        let r = id
            .strip_prefix("dr-")
            .and_then(|n| n.parse().ok())
            .and_then(|n: u64| st.requests.get(&n))
            .filter(|r| r.id == id);
        match r {
            Some(r) => Response::json(200, self.request_json(&st, r, false)),
            None => Response::error(404, "no such destination request"),
        }
    }

    fn hall_call(&self, f: &Fields) -> Response {
        let mut st = self.lock();
        let floor = match floor_field(f, "floor", st.sim.cfg.floors) {
            Ok(x) => x,
            Err(r) => return r,
        };
        let dir = match f.get("direction") {
            Some(JsonValue::Str(s)) if s == "up" => Dir::Up,
            Some(JsonValue::Str(s)) if s == "down" => Dir::Down,
            _ => return Response::error(400, "direction must be \"up\" or \"down\""),
        };
        if (dir == Dir::Up && floor + 1 == st.sim.cfg.floors) || (dir == Dir::Down && floor == 0) {
            return Response::error(400, "no such button on that floor");
        }
        if st.sim.mode_name() == "fire" {
            return Response::error(503, "fire recall: hall buttons are disabled");
        }
        let new = st.sim.press_hall(floor, dir);
        Response::json(
            202,
            format!(
                "{{\"floor\":{floor},\"direction\":\"{}\",\"new\":{new}}}",
                dir.name()
            ),
        )
    }

    fn car_call(&self, car: &str, f: &Fields) -> Response {
        let mut st = self.lock();
        let Some(i) = parse_car(car).filter(|&i| i < st.sim.cars.len()) else {
            return Response::error(404, "no such car");
        };
        let floor = match floor_field(f, "floor", st.sim.cfg.floors) {
            Ok(x) => x,
            Err(r) => return r,
        };
        if st.sim.press_car_call(i, floor) {
            Response::json(
                202,
                format!(
                    "{{\"car\":{},\"floor\":{floor},\"accepted\":true}}",
                    json_string(&car_name(i))
                ),
            )
        } else {
            Response::error(409, "car is not in service or does not serve that floor")
        }
    }

    fn car_json_locked(st: &State, i: usize) -> String {
        let c = &st.sim.cars[i];
        let h = st.sim.cfg.floor_h;
        let mut stops = Vec::new();
        for f in 0..st.sim.cfg.floors {
            if c.all_stops() & (1u64 << f) != 0 {
                stops.push(f.to_string());
            }
        }
        format!(
            "{{\"car\":{},\"state\":\"{}\",\"floor\":{},\"position_m\":{:.2},\"speed_mps\":{:.2},\"doors_open\":{:.2},\"people\":{},\"load_kg\":{:.0},\"stops\":[{}],\"door_cycles\":{},\"odometer_m\":{:.0}}}",
            json_string(&car_name(i)),
            c.state.name(),
            c.floor(h),
            c.measured_m(),
            c.vel,
            c.door,
            c.people(),
            c.load_kg,
            stops.join(","),
            c.door_cycles,
            c.odometer_m,
        )
    }

    fn car_json(&self, car: &str) -> Option<String> {
        let st = self.lock();
        let i = parse_car(car).filter(|&i| i < st.sim.cars.len())?;
        Some(Self::car_json_locked(&st, i))
    }

    fn status_json(&self) -> String {
        let st = self.lock();
        let s = &st.sim;
        let now = s.now();
        let ctl: Vec<String> = st
            .pair
            .status()
            .iter()
            .map(|n| {
                format!(
                    "{{\"name\":\"{}\",\"up\":{},\"token\":{}}}",
                    n.name,
                    n.up,
                    opt_json(n.token)
                )
            })
            .collect();
        let cars: Vec<String> = (0..s.cars.len())
            .map(|i| Self::car_json_locked(&st, i))
            .collect();
        let leader = st.pair.acting(now);
        format!(
            "{{\"virtual_time_s\":{:.1},\"speed\":{},\"mode\":\"{}\",\"leader\":{},\"fencing_token\":{},\"controllers\":[{}],\"cars\":[{}],\"requests\":{},\"pending\":{},\"delivered\":{},\"duplicate_deliveries\":{},\"invariant_violations\":{},\"fenced_rejected\":{}}}",
            now,
            st.speed,
            s.mode_name(),
            leader.map_or("null".into(), |(n, _)| json_string(n)),
            opt_json(leader.map(|(_, t)| t)),
            ctl.join(","),
            cars.join(","),
            st.made,
            st.pending.len(),
            st.delivered,
            s.stats.duplicate_deliveries,
            s.stats.violations,
            s.stats.fenced_rejected,
        )
    }

    fn admin(&self, rest: &[&str], req: &Request, f: &Fields) -> Response {
        let mut st = self.lock();
        let ok = |what: &str| {
            Response::json(
                200,
                format!("{{\"ok\":true,\"action\":{}}}", json_string(what)),
            )
        };
        let resp = match rest {
            ["cars", car, action] => {
                let Some(i) = parse_car(car).filter(|&i| i < st.sim.cars.len()) else {
                    return Response::error(404, "no such car");
                };
                match *action {
                    "breakdown" => {
                        if st.sim.cars[i].state == CarState::OutOfService {
                            return Response::error(409, "car is already out of service");
                        }
                        st.sim.fail_car(i, FaultKind::Drive);
                        ok("breakdown")
                    }
                    "repair" => {
                        if st.sim.repair_car(i) {
                            ok("repair")
                        } else {
                            return Response::error(
                                409,
                                "car is not parked out of service (rescue still running?), or the building is not in normal service",
                            );
                        }
                    }
                    "sensor-fault" => {
                        let mm = req
                            .param("drift_mm_per_m")
                            .map_or(5.0, |v| v.parse().unwrap_or(f64::NAN));
                        if !(0.0..=MAX_DRIFT_MM_PER_M).contains(&mm) {
                            return Response::error(
                                400,
                                &format!("drift_mm_per_m must be a number from 0 to {MAX_DRIFT_MM_PER_M}"),
                            );
                        }
                        st.sim.sensor_fault(i, mm / 1000.0);
                        ok("sensor-fault")
                    }
                    _ => return Response::error(404, "unknown car action"),
                }
            }
            ["fire"] => {
                let floor = match floor_field(f, "floor", st.sim.cfg.floors) {
                    Ok(x) => x,
                    Err(r) => return r,
                };
                // A power loss is no reason to refuse a fire alarm; an alarm
                // that is being reset may go off again.
                if let Mode::Fire {
                    resetting: false, ..
                } = st.sim.mode
                {
                    return Response::error(409, "a fire recall is already running");
                }
                st.sim.fire_alarm(floor);
                ok("fire")
            }
            ["fire", "reset"] => {
                if st.sim.mode_name() != "fire" {
                    return Response::error(409, "no fire recall to reset");
                }
                st.sim.fire_reset();
                ok("fire-reset")
            }
            ["power"] => match f.get("on") {
                Some(JsonValue::Bool(false)) if !st.sim.mains_out() => {
                    st.sim.power_loss();
                    ok("power-loss")
                }
                Some(JsonValue::Bool(true)) if st.sim.mains_out() => {
                    st.sim.power_restored();
                    ok("power-restored")
                }
                Some(JsonValue::Bool(_)) => {
                    return Response::error(409, "power is already in that state")
                }
                _ => return Response::error(400, "body must be {\"on\":true|false}"),
            },
            ["controllers", name, action @ ("crash" | "restart")] => {
                let now = st.sim.now();
                if !st.pair.set_up(name, *action == "restart", now) {
                    return Response::error(404, "controllers are ctl-a and ctl-b");
                }
                // A dead process dispatches nothing from this moment on.
                st.sim.leader_token = st.pair.acting(now).map(|(_, t)| t);
                ok(action)
            }
            ["clock"] => match num(f, "speed") {
                Some(s) if (0.0..=200.0).contains(&s) => {
                    st.speed = s;
                    st.target_s = st.sim.now();
                    ok("clock")
                }
                _ => return Response::error(400, "speed must be 0 to 200"),
            },
            ["clock", "advance"] => match num(f, "seconds") {
                Some(s) if s > 0.0 && s <= 86_400.0 => {
                    drop(st);
                    self.advance(s);
                    return ok("advance");
                }
                _ => return Response::error(400, "seconds must be above 0 and at most 86400"),
            },
            _ => return Response::error(404, "unknown admin action"),
        };
        let now_ms = (st.sim.now() * 1000.0) as u64;
        drop(st);
        self.emit(
            LogLine::new(wall_ms(), "warn", "operator action")
                .str("path", &req.path)
                .num("virtual_ms", now_ms)
                .finish(),
        );
        resp
    }

    /// Prometheus text.
    pub fn render_metrics(&self) -> String {
        let mut out = String::new();
        let m = &self.metrics;
        m.requests.render_into(
            &mut out,
            "elevator_http_requests_total",
            "HTTP requests by endpoint and status.",
        );
        m.latency_us.render(
            &mut out,
            "elevator_http_request_duration_seconds",
            "HTTP request latency.",
            1e6,
        );
        m.destination_requests.render_into(
            &mut out,
            "elevator_destination_requests_total",
            "Destination requests by result (new, duplicate, conflict, rejected).",
        );
        render_scalar(
            &mut out,
            "elevator_passengers_delivered_total",
            "API passengers delivered to their floor.",
            "counter",
            m.delivered.load(Ordering::Relaxed) as i64,
        );
        m.wait_ms.render(
            &mut out,
            "elevator_wait_seconds",
            "Hall wait of delivered passengers (virtual time).",
            1e3,
        );
        m.journey_ms.render(
            &mut out,
            "elevator_journey_seconds",
            "Arrival at the hall to arrival at the floor (virtual time).",
            1e3,
        );
        let st = self.lock();
        let s = &st.sim;
        let now = s.now();
        for (i, c) in s.cars.iter().enumerate() {
            let k = CarState::ALL
                .iter()
                .position(|x| *x == c.state)
                .unwrap_or(0);
            m.car_state.set(&[&car_name(i)], k as i64);
        }
        m.car_state.render_into(
            &mut out,
            "elevator_car_state",
            "Car state: 0 idle, 1 moving up, 2 moving down, 3 doors opening, 4 doors open, 5 doors closing, 6 out of service, 7 fire service.",
        );
        let _ = writeln!(out, "# HELP elevator_car_load_people People in each car.\n# TYPE elevator_car_load_people gauge");
        for (i, c) in s.cars.iter().enumerate() {
            let _ = writeln!(
                out,
                "elevator_car_load_people{{car=\"{}\"}} {}",
                car_name(i),
                c.people()
            );
        }
        let _ = writeln!(out, "# HELP elevator_door_cycles_total Door open-close cycles per car.\n# TYPE elevator_door_cycles_total counter");
        for (i, c) in s.cars.iter().enumerate() {
            let _ = writeln!(
                out,
                "elevator_door_cycles_total{{car=\"{}\"}} {}",
                car_name(i),
                c.door_cycles
            );
        }
        let waiting: usize = (0..s.cfg.floors)
            .map(|f| s.waiting_at(f, Dir::Up).len() + s.waiting_at(f, Dir::Down).len())
            .sum();
        let scalars: [(&str, &str, &str, i64); 10] = [
            (
                "elevator_virtual_time_seconds",
                "Virtual clock.",
                "gauge",
                now as i64,
            ),
            (
                "elevator_waiting_passengers",
                "People waiting at a hall now.",
                "gauge",
                waiting as i64,
            ),
            (
                "elevator_pending_requests",
                "API requests not yet delivered.",
                "gauge",
                st.pending.len() as i64,
            ),
            (
                "elevator_leader_fencing_token",
                "Fencing token of the dispatching controller (0: none).",
                "gauge",
                st.pair.acting(now).map_or(0, |(_, t)| t as i64),
            ),
            (
                "elevator_controller_failovers_total",
                "Lease grants after the first.",
                "counter",
                st.pair.failovers as i64,
            ),
            (
                "elevator_fenced_commands_total",
                "Commands refused by cars for an old token.",
                "counter",
                s.stats.fenced_rejected as i64,
            ),
            (
                "elevator_invariant_violations_total",
                "Safety invariant violations (must stay 0).",
                "counter",
                s.stats.violations as i64,
            ),
            (
                "elevator_duplicate_deliveries_total",
                "Passengers delivered twice (must stay 0).",
                "counter",
                s.stats.duplicate_deliveries as i64,
            ),
            (
                "elevator_reassigned_calls_total",
                "Calls moved off a car that broke down.",
                "counter",
                s.stats.reassigned_breakdown as i64,
            ),
            (
                "elevator_sensor_faults_detected_total",
                "Encoder faults caught by the plausibility check.",
                "counter",
                s.stats.sensor_faults_detected as i64,
            ),
        ];
        for (name, help, kind, v) in scalars {
            render_scalar(&mut out, name, help, kind, v);
        }
        let mode = match s.mode_name() {
            "normal" => 0,
            "fire" => 1,
            _ => 2,
        };
        render_scalar(
            &mut out,
            "elevator_mode",
            "Building mode: 0 normal, 1 fire recall, 2 power loss.",
            "gauge",
            mode,
        );
        out
    }

    /// Destination requests in memory: (id, delivered).
    pub fn requests(&self) -> Vec<(String, bool)> {
        self.lock()
            .requests
            .values()
            .map(|r| (r.id.clone(), r.delivered))
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn svc() -> Service {
        Service::new(ServiceConfig {
            speed: 0.0,
            ..ServiceConfig::default()
        })
    }

    fn post(s: &Service, path: &str, body: &str, key: Option<&str>) -> Response {
        let mut headers = Vec::new();
        if let Some(k) = key {
            headers.push(("idempotency-key".to_string(), k.to_string()));
        }
        s.handle(&Request {
            method: "POST".into(),
            path: path.into(),
            query: Vec::new(),
            headers,
            body: body.as_bytes().to_vec(),
        })
    }

    #[test]
    fn the_flat_json_parser_takes_what_the_api_needs() {
        let f = parse_flat_json(r#"{ "from": 0, "to":17, "who":"a\"b", "ok": true, "x": null }"#)
            .unwrap();
        assert_eq!(f["from"], JsonValue::Num(0.0));
        assert_eq!(f["who"], JsonValue::Str("a\"b".into()));
        assert_eq!(f["ok"], JsonValue::Bool(true));
        assert!(parse_flat_json(r#"{"a":{"b":1}}"#).is_err());
        assert!(parse_flat_json("[1]").is_err());
        assert!(parse_flat_json(r#"{"a":1"#).is_err());
        assert!(parse_flat_json("").unwrap().is_empty());
    }

    #[test]
    fn a_destination_request_is_carried_and_retries_are_idempotent() {
        let s = svc();
        s.advance(1.0);
        let r = post(
            &s,
            "/v1/destination-requests",
            r#"{"from":0,"to":17}"#,
            Some("k1"),
        );
        assert_eq!(r.status, 202, "{}", r.body);
        assert!(r.body.contains("\"id\":\"dr-000001\""));
        let again = post(
            &s,
            "/v1/destination-requests",
            r#"{"from":0,"to":17}"#,
            Some("k1"),
        );
        assert_eq!(again.status, 200);
        assert!(again.body.contains("\"duplicate\":true") && again.body.contains("dr-000001"));
        let clash = post(
            &s,
            "/v1/destination-requests",
            r#"{"from":0,"to":18}"#,
            Some("k1"),
        );
        assert_eq!(clash.status, 409);
        s.advance(120.0);
        assert_eq!(s.requests(), vec![("dr-000001".to_string(), true)]);
        assert_eq!(s.metrics().delivered.load(Ordering::Relaxed), 1);
    }

    #[test]
    fn bad_input_is_refused_with_400() {
        let s = svc();
        for body in [
            r#"{"from":0}"#,
            r#"{"from":0,"to":40}"#,
            r#"{"from":3,"to":3}"#,
            r#"{"from":1.5,"to":3}"#,
            "nope",
        ] {
            assert_eq!(
                post(&s, "/v1/destination-requests", body, None).status,
                400,
                "{body}"
            );
        }
        assert_eq!(
            post(
                &s,
                "/v1/hall-calls",
                r#"{"floor":0,"direction":"down"}"#,
                None
            )
            .status,
            400
        );
        assert_eq!(
            post(&s, "/v1/cars/Z/car-calls", r#"{"floor":3}"#, None).status,
            404
        );
    }

    #[test]
    fn endpoints_are_labelled_for_metrics() {
        assert_eq!(
            endpoint("/v1/destination-requests/dr-1"),
            "destination-requests"
        );
        assert_eq!(endpoint("/v1/admin/fire"), "admin");
        assert_eq!(endpoint("/metrics"), "metrics");
        assert_eq!(endpoint("/x/y"), "other");
    }
}
