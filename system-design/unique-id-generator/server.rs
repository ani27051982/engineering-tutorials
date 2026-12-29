//! The ID service: every generator behind a small JSON-over-HTTP API.
//!
//! | Method and path | Answer |
//! |---|---|
//! | `GET /healthz` | `{"status":"ok","datacenter":1,"worker":7}` |
//! | `GET /snowflake?count=N` | `{"ids":["...", ...]}` (N from 1 to 1000, default 1) |
//! | `GET /snowflake/<id>` | the ID's fields: timestamp, datacenter, worker, sequence |
//! | `GET /uuid/v4?count=N`, `GET /uuid/v7?count=N` | `{"ids":["0190...", ...]}` |
//! | `GET /ulid?count=N` | `{"ids":["01KDV...", ...]}` |
//! | `GET /ticket?count=N` | IDs from the segment allocator over the ticket pair |
//! | `GET /metrics` | Prometheus text: IDs issued, sequence exhaustion waits, clock rollback events, request latency histogram |
//!
//! Every response of the service carries an `X-Request-Id` (the client's, if
//! it is 1 to 64 visible ASCII characters, otherwise `req-<n>`), and every
//! such request writes one JSON log line with that id, the path, the status
//! and the duration. (What [`crate::http`] turns away before it is a request
//! has neither.)
//!
//! IDs are sent as JSON *strings*, even the numeric ones: JavaScript numbers
//! are doubles and silently round integers above 2^53, which every Snowflake
//! ID made more than 2^31 ms (about 24.9 days) after its epoch exceeds. (Twitter's API
//! returns `id_str` next to `id` for this reason.)
//!
//! Errors: `400` for a bad `count` or ID, `404` for an unknown path, `405`
//! for anything but GET, `503` (with `Retry-After`) when the clock moved
//! backwards or no ticket server is reachable.
//!
//! Author: Animesh Kumar Dubey

use crate::clock::Clock;
use crate::http::{json_string, Handler, Request, Response};
use crate::metrics::{render_scalar, Counter, Histogram, LabeledCounter, LogBuffer, LogLine};
use crate::rng::Rng;
use crate::snowflake::{decompose, Snowflake, SnowflakeError};
use crate::ticket::{SegmentAllocator, TicketPair};
use crate::ulid::MonotonicUlid;
use crate::uuid::{Uuid, UuidV7Generator};
use std::io::Write as _;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::time::Instant;

/// Most IDs one request may ask for.
pub const MAX_COUNT: usize = 1000;

/// Settings for [`IdService::new`].
pub struct ServiceConfig {
    /// The service's clock.
    pub clock: Arc<dyn Clock>,
    /// Makes one random source per generator (called three times).
    pub rng: Box<dyn FnMut() -> Box<dyn Rng>>,
    /// Snowflake epoch in Unix ms.
    pub epoch_ms: u64,
    /// Snowflake datacenter number (0..=31).
    pub datacenter: u64,
    /// Snowflake worker number (0..=31).
    pub worker: u64,
    /// IDs per segment for `/ticket`.
    pub segment_size: u64,
}

/// The service's own metrics (served on `GET /metrics`).
pub struct ServiceMetrics {
    /// Requests by endpoint and status code.
    pub requests: LabeledCounter,
    /// IDs delivered in successful responses, by scheme.
    pub ids_issued: LabeledCounter,
    /// Times the Snowflake sequence ran out inside a millisecond.
    pub sequence_waits: Counter,
    /// Milliseconds spent waiting for that.
    pub sequence_wait_ms: Counter,
    /// Clock steps backwards detected (one per step).
    pub clock_rollbacks: Counter,
    /// Calls refused because of a clock step.
    pub clock_rollback_refusals: Counter,
    /// Request latency in microseconds (rendered in seconds).
    pub latency_us: Histogram,
}

impl ServiceMetrics {
    fn new() -> Self {
        ServiceMetrics {
            requests: LabeledCounter::new(&["endpoint", "status"]),
            ids_issued: LabeledCounter::new(&["scheme"]),
            sequence_waits: Counter::default(),
            sequence_wait_ms: Counter::default(),
            clock_rollbacks: Counter::default(),
            clock_rollback_refusals: Counter::default(),
            latency_us: Histogram::latency_us(),
        }
    }
}

/// All generators of one service instance, each behind its own mutex so
/// that a burst of UUID requests does not wait for Snowflake.
pub struct IdService {
    snowflake: Mutex<Snowflake>,
    v4: Mutex<Box<dyn Rng>>,
    v7: Mutex<UuidV7Generator>,
    ulid: Mutex<MonotonicUlid>,
    tickets: Mutex<SegmentAllocator>,
    epoch_ms: u64,
    datacenter: u64,
    worker: u64,
    clock: Arc<dyn Clock>,
    metrics: ServiceMetrics,
    in_rollback: AtomicBool,
    next_request: AtomicU64,
    logs: LogBuffer,
    log_to_stderr: AtomicBool,
}

/// Lines kept by [`IdService::recent_logs`].
pub const LOG_LINES_KEPT: usize = 512;

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    // A panic while holding a generator lock cannot leave it half-updated
    // in a way that repeats IDs (every update is a single assignment), so a
    // poisoned lock is safe to keep using.
    m.lock().unwrap_or_else(|p| p.into_inner())
}

impl IdService {
    /// Build the service; fails if the Snowflake node numbers are invalid.
    /// Its ticket servers count in memory, so a new service starts at ticket
    /// 1 again: fine for a test, and [`IdService::with_tickets`] for the rest.
    pub fn new(mut cfg: ServiceConfig) -> Result<Self, SnowflakeError> {
        let snowflake =
            Snowflake::new(cfg.clock.clone(), cfg.epoch_ms, cfg.datacenter, cfg.worker)?;
        let refill = cfg.segment_size / 5; // prefetch when 20% are left
        Ok(IdService {
            snowflake: Mutex::new(snowflake),
            v4: Mutex::new((cfg.rng)()),
            v7: Mutex::new(UuidV7Generator::new(cfg.clock.clone(), (cfg.rng)())),
            ulid: Mutex::new(MonotonicUlid::new(cfg.clock.clone(), (cfg.rng)())),
            tickets: Mutex::new(
                SegmentAllocator::new(TicketPair::new(), cfg.segment_size.max(1), refill)
                    .expect("segment size is at least 1"),
            ),
            epoch_ms: cfg.epoch_ms,
            datacenter: cfg.datacenter,
            worker: cfg.worker,
            clock: cfg.clock,
            metrics: ServiceMetrics::new(),
            in_rollback: AtomicBool::new(false),
            next_request: AtomicU64::new(0),
            logs: LogBuffer::new(LOG_LINES_KEPT),
            log_to_stderr: AtomicBool::new(false),
        })
    }

    /// Take tickets from `source` instead, for example a [`TicketPair::open`]
    /// whose counters survive a restart.
    pub fn with_tickets(self, source: TicketPair) -> Self {
        *lock(&self.tickets).source_mut() = source;
        self
    }

    /// The service's metrics.
    pub fn metrics(&self) -> &ServiceMetrics {
        &self.metrics
    }

    /// Also write every log line to standard error (the `idserver` binary
    /// turns this on; tests read [`IdService::recent_logs`] instead).
    pub fn log_to_stderr(&self, on: bool) {
        self.log_to_stderr.store(on, Ordering::Relaxed);
    }

    /// The last [`LOG_LINES_KEPT`] structured log lines, oldest first.
    pub fn recent_logs(&self) -> Vec<String> {
        self.logs.lines()
    }

    fn log(&self, line: String) {
        if self.log_to_stderr.load(Ordering::Relaxed) {
            // Not `eprintln!`: it panics when the line cannot be written (a
            // full disk, a closed pipe), and a lost log line must not stop
            // the IDs.
            let _ = writeln!(std::io::stderr(), "{line}");
        }
        self.logs.push(line);
    }

    /// The ticket allocator, so tests (and an admin endpoint, if you add
    /// one) can take ticket servers down.
    pub fn tickets(&self) -> MutexGuard<'_, SegmentAllocator> {
        lock(&self.tickets)
    }

    /// This service as an HTTP handler for [`crate::http::Server`]: adds the
    /// `X-Request-Id` header and writes one structured log line per request.
    pub fn handler(self: Arc<Self>) -> Handler {
        Arc::new(move |req: &Request| {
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
            let mut line = LogLine::new(self.clock.now_ms(), level, "request")
                .str("request_id", &rid)
                .str("method", &req.method)
                .str("path", &req.path)
                .num("status", resp.status as u64)
                .num("duration_us", started.elapsed().as_micros() as u64);
            if resp.status >= 400 {
                line = line.str("error", &resp.body);
            }
            self.log(line.finish());
            resp.with_header("X-Request-Id", &rid)
        })
    }

    /// Route one request and record its metrics. Apart from the latency
    /// histogram, a pure function of the request and the generators'
    /// state, so it can be unit-tested without sockets.
    pub fn handle(&self, req: &Request) -> Response {
        let started = Instant::now();
        let resp = self.route(req);
        self.metrics
            .requests
            .add(&[endpoint(&req.path), &resp.status.to_string()], 1);
        self.metrics
            .latency_us
            .observe(started.elapsed().as_micros() as u64);
        resp
    }

    fn route(&self, req: &Request) -> Response {
        if req.method != "GET" {
            return Response::error(405, "only GET is supported").with_header("Allow", "GET");
        }
        let segments: Vec<&str> = req.path.trim_matches('/').split('/').collect();
        match segments.as_slice() {
            ["healthz"] => Response::json(
                200,
                format!(
                    "{{\"status\":\"ok\",\"datacenter\":{},\"worker\":{}}}",
                    self.datacenter, self.worker
                ),
            ),
            ["metrics"] => Response::text(
                200,
                "text/plain; version=0.0.4; charset=utf-8",
                self.render_metrics(),
            ),
            ["snowflake"] => self.many(req, "snowflake", |s| s.next_snowflake()),
            ["snowflake", id] => self.explain(id),
            ["uuid", "v4"] => self.many(req, "uuid_v4", |s| {
                Ok(Uuid::new_v4(lock(&s.v4).as_mut()).to_string())
            }),
            ["uuid", "v7"] => self.many(req, "uuid_v7", |s| Ok(lock(&s.v7).next().to_string())),
            ["ulid"] => self.many(req, "ulid", |s| {
                lock(&s.ulid)
                    .next()
                    .map(|u| u.to_string())
                    .map_err(|e| Fail::Other(e.to_string()))
            }),
            ["ticket"] => self.many(req, "ticket", |s| {
                lock(&s.tickets)
                    .next_id()
                    .map(|id| id.to_string())
                    .map_err(|e| Fail::Down(e.to_string()))
            }),
            _ => Response::error(404, "no such endpoint"),
        }
    }

    fn next_snowflake(&self) -> Result<String, Fail> {
        let mut g = lock(&self.snowflake);
        let before = g.waited_ms();
        let r = g.next_id();
        let waited = g.waited_ms() - before;
        drop(g);
        if waited > 0 {
            self.metrics.sequence_waits.inc();
            self.metrics.sequence_wait_ms.add(waited);
        }
        match r {
            Ok(id) => {
                self.in_rollback.store(false, Ordering::Relaxed);
                Ok(id.to_string())
            }
            Err(e @ SnowflakeError::ClockMovedBackwards { .. }) => {
                if !self.in_rollback.swap(true, Ordering::Relaxed) {
                    self.metrics.clock_rollbacks.inc();
                }
                self.metrics.clock_rollback_refusals.inc();
                Err(Fail::from(e))
            }
            Err(e) => Err(Fail::from(e)),
        }
    }

    /// The metrics in the Prometheus text exposition format.
    pub fn render_metrics(&self) -> String {
        let m = &self.metrics;
        let mut out = String::new();
        render_scalar(
            &mut out,
            "idgen_node_info",
            &format!(
                "Constant 1; this node is datacenter {} worker {}.",
                self.datacenter, self.worker
            ),
            "gauge",
            1,
        );
        m.requests.render_into(
            &mut out,
            "idgen_requests_total",
            "HTTP requests by endpoint and status.",
        );
        m.ids_issued.render_into(
            &mut out,
            "idgen_ids_issued_total",
            "IDs delivered in successful responses, by scheme.",
        );
        for (name, help, c) in [
            (
                "idgen_sequence_exhaustion_waits_total",
                "Times the Snowflake sequence ran out inside one millisecond and the node waited.",
                &m.sequence_waits,
            ),
            (
                "idgen_sequence_exhaustion_wait_milliseconds_total",
                "Milliseconds spent waiting for the next millisecond.",
                &m.sequence_wait_ms,
            ),
            (
                "idgen_clock_rollback_events_total",
                "Clock steps backwards detected by the Snowflake generator.",
                &m.clock_rollbacks,
            ),
            (
                "idgen_clock_rollback_refusals_total",
                "Snowflake calls refused (503) because the clock was behind the last ID.",
                &m.clock_rollback_refusals,
            ),
        ] {
            render_scalar(&mut out, name, help, "counter", c.get() as i64);
        }
        let (cached, fetches) = {
            let t = self.tickets();
            (t.cached(), t.fetches())
        };
        render_scalar(
            &mut out,
            "idgen_ticket_cached_ids",
            "Ticket IDs cached in memory (current and prefetched segment).",
            "gauge",
            cached as i64,
        );
        render_scalar(
            &mut out,
            "idgen_ticket_segment_fetches_total",
            "Segments fetched from the ticket servers.",
            "counter",
            fetches as i64,
        );
        m.latency_us.render(
            &mut out,
            "idgen_request_duration_seconds",
            "Time to handle one request.",
            1e6,
        );
        out
    }

    fn many(
        &self,
        req: &Request,
        scheme: &str,
        mut one: impl FnMut(&Self) -> Result<String, Fail>,
    ) -> Response {
        let count = match req.param("count") {
            None => 1,
            Some(c) => match c.parse::<usize>() {
                Ok(n) if (1..=MAX_COUNT).contains(&n) => n,
                _ => {
                    return Response::error(
                        400,
                        &format!("count must be an integer from 1 to {MAX_COUNT}"),
                    )
                }
            },
        };
        let mut ids = Vec::with_capacity(count);
        for _ in 0..count {
            match one(self) {
                Ok(id) => ids.push(json_string(&id)),
                Err(Fail::Clock { wait_ms, message }) => {
                    let secs = wait_ms.div_ceil(1000).max(1);
                    return Response::error(503, &message)
                        .with_header("Retry-After", &secs.to_string());
                }
                Err(Fail::Down(message)) => {
                    return Response::error(503, &message).with_header("Retry-After", "1");
                }
                Err(Fail::Other(message)) => return Response::error(500, &message),
            }
        }
        self.metrics.ids_issued.add(&[scheme], count as u64);
        Response::json(200, format!("{{\"ids\":[{}]}}", ids.join(",")))
    }

    fn explain(&self, raw: &str) -> Response {
        let Ok(id) = raw.parse::<u64>() else {
            return Response::error(400, "not a 64-bit unsigned integer");
        };
        let p = decompose(id);
        Response::json(
            200,
            format!(
                "{{\"id\":\"{id}\",\"timestamp_ms\":{},\"unix_ms\":{},\"datacenter\":{},\"worker\":{},\"sequence\":{}}}",
                p.timestamp_ms,
                p.timestamp_ms + self.epoch_ms,
                p.datacenter,
                p.worker,
                p.sequence
            ),
        )
    }
}

/// The `endpoint` label for a path (a fixed set, so a client cannot create
/// unbounded label values by requesting random paths).
fn endpoint(path: &str) -> &'static str {
    let segments: Vec<&str> = path.trim_matches('/').split('/').collect();
    match segments.as_slice() {
        ["healthz"] => "healthz",
        ["metrics"] => "metrics",
        ["snowflake"] => "snowflake",
        ["snowflake", _] => "snowflake_explain",
        ["uuid", "v4"] => "uuid_v4",
        ["uuid", "v7"] => "uuid_v7",
        ["ulid"] => "ulid",
        ["ticket"] => "ticket",
        _ => "other",
    }
}

/// The client's `X-Request-Id`, if it is 1 to 64 visible ASCII characters
/// (anything else could break a log line or flood the logs).
fn request_id(req: &Request) -> Option<String> {
    let v = req.header("x-request-id")?;
    (!v.is_empty() && v.len() <= 64 && v.bytes().all(|b| b.is_ascii_graphic()))
        .then(|| v.to_string())
}

/// How a generator failed, mapped to a status code.
enum Fail {
    Clock { wait_ms: u64, message: String },
    Down(String),
    Other(String),
}

impl From<SnowflakeError> for Fail {
    fn from(e: SnowflakeError) -> Self {
        match e {
            SnowflakeError::ClockMovedBackwards { last_ms, now_ms } => Fail::Clock {
                wait_ms: last_ms - now_ms,
                message: e.to_string(),
            },
            other => Fail::Other(other.to_string()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::clock::FakeClock;
    use crate::rng::SplitMix64;
    use crate::snowflake::TUTORIAL_EPOCH_MS;

    fn service(clock: Arc<FakeClock>) -> IdService {
        let mut seed = 0;
        IdService::new(ServiceConfig {
            clock,
            rng: Box::new(move || {
                seed += 1;
                Box::new(SplitMix64::new(seed)) as Box<dyn Rng>
            }),
            epoch_ms: TUTORIAL_EPOCH_MS,
            datacenter: 1,
            worker: 7,
            segment_size: 10,
        })
        .unwrap()
    }

    fn get(s: &IdService, target: &str) -> Response {
        let (path, query) = target.split_once('?').unwrap_or((target, ""));
        let query = query.split('&').filter(|p| !p.is_empty()).map(|p| {
            let (k, v) = p.split_once('=').unwrap_or((p, ""));
            (k.to_string(), v.to_string())
        });
        s.handle(&Request {
            method: "GET".into(),
            path: path.into(),
            query: query.collect(),
            headers: vec![],
            body: vec![],
        })
    }

    #[test]
    fn routes() {
        let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 5));
        let s = service(clock);
        assert_eq!(
            get(&s, "/healthz").body,
            "{\"status\":\"ok\",\"datacenter\":1,\"worker\":7}"
        );
        let r = get(&s, "/snowflake?count=3");
        assert_eq!(r.status, 200);
        assert_eq!(r.body.matches(',').count(), 2);
        assert!(get(&s, "/uuid/v4").body.contains("-4"));
        assert!(get(&s, "/uuid/v7?count=2").body.starts_with("{\"ids\":[\""));
        assert_eq!(get(&s, "/ulid").body.len(), "{\"ids\":[\"\"]}".len() + 26);
        assert_eq!(get(&s, "/ticket?count=2").body, "{\"ids\":[\"1\",\"3\"]}");
        let id = crate::snowflake::SnowflakeParts {
            timestamp_ms: 5,
            datacenter: 1,
            worker: 7,
            sequence: 2,
        }
        .compose();
        assert_eq!(
            get(&s, &format!("/snowflake/{id}")).body,
            format!("{{\"id\":\"{id}\",\"timestamp_ms\":5,\"unix_ms\":{},\"datacenter\":1,\"worker\":7,\"sequence\":2}}", TUTORIAL_EPOCH_MS + 5)
        );
    }

    #[test]
    fn client_errors() {
        let s = service(Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS)));
        for bad in [
            "/snowflake?count=0",
            "/snowflake?count=1001",
            "/ulid?count=x",
            "/snowflake/abc",
        ] {
            assert_eq!(get(&s, bad).status, 400, "{bad}");
        }
        assert_eq!(get(&s, "/nope").status, 404);
        let post = Request {
            method: "POST".into(),
            path: "/ulid".into(),
            query: vec![],
            headers: vec![],
            body: vec![],
        };
        assert_eq!(s.handle(&post).status, 405);
    }

    #[test]
    fn clock_backwards_is_503_with_retry_after() {
        let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 10_000));
        let s = service(clock.clone());
        get(&s, "/snowflake");
        clock.rewind(2_500);
        let r = get(&s, "/snowflake");
        assert_eq!(r.status, 503);
        assert_eq!(
            r.headers,
            vec![("Retry-After".to_string(), "3".to_string())]
        );
        clock.advance(2_500);
        assert_eq!(get(&s, "/snowflake").status, 200);
    }

    #[test]
    fn tickets_down_is_503() {
        let s = service(Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS)));
        s.tickets().source_mut().set_up("A", false);
        s.tickets().source_mut().set_up("B", false);
        assert_eq!(get(&s, "/ticket").status, 503);
    }

    #[test]
    fn before_epoch_is_500() {
        let s = service(Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS - 1)));
        assert_eq!(get(&s, "/snowflake").status, 500);
    }

    #[test]
    fn invalid_node_is_refused() {
        let r = IdService::new(ServiceConfig {
            clock: Arc::new(FakeClock::new(0)),
            rng: Box::new(|| Box::new(SplitMix64::new(1)) as Box<dyn Rng>),
            epoch_ms: 0,
            datacenter: 40,
            worker: 0,
            segment_size: 1,
        });
        assert!(r.is_err());
    }

    #[test]
    fn metrics_count_ids_waits_and_rollbacks() {
        let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 10_000));
        let s = service(clock.clone());
        // 5 x 1,000 Snowflake IDs in one millisecond: the sequence (4,096
        // per ms) runs out once.
        for _ in 0..5 {
            assert_eq!(get(&s, "/snowflake?count=1000").status, 200);
        }
        get(&s, "/uuid/v7?count=3");
        clock.rewind(50);
        for _ in 0..3 {
            assert_eq!(get(&s, "/snowflake").status, 503);
        }
        clock.advance(60);
        get(&s, "/snowflake");
        clock.rewind(20);
        get(&s, "/snowflake");
        let m = s.metrics();
        assert_eq!(m.ids_issued.get(&["snowflake"]), 5_001);
        assert_eq!(m.ids_issued.get(&["uuid_v7"]), 3);
        assert_eq!((m.sequence_waits.get(), m.sequence_wait_ms.get()), (1, 1));
        assert_eq!(
            m.clock_rollbacks.get(),
            2,
            "two steps, however many refusals"
        );
        assert_eq!(m.clock_rollback_refusals.get(), 4);
        assert_eq!(m.requests.get(&["snowflake", "503"]), 4);
        let r = get(&s, "/metrics");
        assert_eq!(r.status, 200);
        assert!(r.headers[0].1.starts_with("text/plain; version=0.0.4"));
        for line in [
            "idgen_ids_issued_total{scheme=\"snowflake\"} 5001\n",
            "idgen_sequence_exhaustion_waits_total 1\n",
            "idgen_clock_rollback_events_total 2\n",
            "idgen_requests_total{endpoint=\"snowflake\",status=\"200\"} 6\n",
            "idgen_request_duration_seconds_count 11\n",
            "idgen_node_info 1\n",
            "idgen_ticket_cached_ids 0\n",
        ] {
            assert!(r.body.contains(line), "missing {line:?} in\n{}", r.body);
        }
        assert_eq!(endpoint("/random/path"), "other");
        assert_eq!(endpoint("/snowflake/1"), "snowflake_explain");
    }

    #[test]
    fn handler_adds_a_request_id_and_logs_one_json_line() {
        let s = Arc::new(service(Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 7))));
        let h = s.clone().handler();
        let mut req = Request {
            method: "GET".into(),
            path: "/snowflake".into(),
            query: vec![],
            headers: vec![("x-request-id".into(), "abc-123".into())],
            body: vec![],
        };
        let r = h(&req);
        assert!(r
            .headers
            .contains(&("X-Request-Id".to_string(), "abc-123".to_string())));
        req.headers = vec![("x-request-id".into(), "bad id with spaces".into())];
        req.path = "/nope".into();
        let r = h(&req);
        assert!(r
            .headers
            .contains(&("X-Request-Id".to_string(), "req-1".to_string())));
        let logs = s.recent_logs();
        assert_eq!(logs.len(), 2);
        assert!(logs[0].starts_with(&format!(
            "{{\"ts_ms\":{},\"level\":\"info\"",
            TUTORIAL_EPOCH_MS + 7
        )));
        assert!(logs[0].contains("\"request_id\":\"abc-123\""));
        assert!(logs[1].contains("\"level\":\"warn\"") && logs[1].contains("\"status\":404"));
        s.log_to_stderr(false);
    }
}
