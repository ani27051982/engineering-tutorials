//! The cache service: one [`TieredCache`] in front of the simulated
//! database, over HTTP.
//!
//! | Method and path | Answer |
//! |---|---|
//! | `GET /health` | `{"status":"ok"}` |
//! | `GET /items/{id}` | the value as text; `X-Cache-Source` is `memory`, `flash` or `db`, with `X-Item-Version` and `X-Rebuild-Cost-Us` |
//! | `PUT /items/{id}?cost_us=N` (body: the value) | writes the database and drops the item from both tiers |
//! | `GET /inspect/{id}` | which tiers hold an existing item (reading this is not a hit) |
//! | `GET /policy` | the policy, its budget and the length of its queues |
//! | `GET /metrics` | Prometheus text |
//! | `POST /admin/flash/fail`, `POST /admin/flash/recover` | lose the flash tier, bring an empty one back |
//! | `POST /admin/clock/advance?ms=N` | move the clock of the write budget |
//!
//! The cache is behind a read-write lock. A hit takes the shared side; only
//! a policy that must reorder takes the exclusive side as well, and
//! `cae_hit_locks_total` counts both.
//!
//! Author: Animesh Kumar Dubey

use crate::db::{Database, Row};
use crate::flash::{Admission, FlashConfig, Offer};
use crate::http::{header, json_string, Handler, Request, Response};
use crate::metrics::{Histogram, Page};
use crate::policy::{Item, PolicyKind};
use crate::sim::Source;
use crate::tier::{Lookup, TieredCache};
use std::collections::{BTreeMap, VecDeque};
use std::io::Write as _;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError, RwLock, RwLockReadGuard, RwLockWriteGuard};
use std::time::{Instant, SystemTime, UNIX_EPOCH};

/// Log lines kept for [`CacheService::recent_logs`].
pub const LOG_LINES_KEPT: usize = 256;
/// The largest rebuild time a `PUT` may set: one minute, 30 times the
/// slowest original row. Without a limit one absurd value outranks every
/// other item in GDSF and overflows the sums of database time.
pub const MAX_COST_US: u64 = 60_000_000;
/// How far `POST /admin/clock/advance` may move the clock, all calls
/// together: ten years. So the clock never overflows.
pub const MAX_ADVANCE_US: u64 = 315_360_000_000_000;

/// How to build the service.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ServiceConfig {
    /// The eviction policy of the memory tier.
    pub policy: PolicyKind,
    /// Bytes of values kept in memory.
    pub memory_bytes: u64,
    /// The simulated flash tier, if any.
    pub flash: Option<FlashConfig>,
    /// Make every database read take its rebuild cost.
    pub wait_for_db: bool,
}

impl Default for ServiceConfig {
    /// GDSF over 8 MB of memory with 64 MB of flash behind it: items read
    /// again in memory are written, at most three times the flash per day.
    fn default() -> Self {
        let capacity = 64_000_000;
        ServiceConfig {
            policy: PolicyKind::Gdsf,
            memory_bytes: 8_000_000,
            flash: Some(FlashConfig {
                capacity,
                admission: Admission::Reread,
                budget_per_day: Some(3 * capacity),
                remember: 20_000,
            }),
            wait_for_db: false,
        }
    }
}

/// Reads, bytes and database time per [`Source`].
#[derive(Debug, Default)]
struct PerSource {
    reads: AtomicU64,
    bytes: AtomicU64,
    cost_us: AtomicU64,
}

/// The service.
pub struct CacheService {
    cache: RwLock<TieredCache<Arc<Row>>>,
    db: Database,
    started: Instant,
    clock_offset_us: AtomicU64,
    sources: [PerSource; 3],
    stale_fills: AtomicU64,
    requests: Mutex<BTreeMap<(&'static str, u16), u64>>,
    latency: Histogram,
    next_request: AtomicU64,
    logs: Mutex<VecDeque<String>>,
    log_to_stderr: AtomicBool,
}

/// Every source with its label, in the order of [`CacheService::sources`].
const SOURCES: [(Source, &str); 3] = [
    (Source::Memory, "memory"),
    (Source::Flash, "flash"),
    (Source::Database, "db"),
];

/// Metric labels come from this list, never from the path itself: a crawler
/// that tries random paths must not create one series each.
const ENDPOINTS: [&str; 6] = ["health", "items", "inspect", "policy", "metrics", "admin"];

fn endpoint(path: &str) -> &'static str {
    let first = path.split('/').nth(1).unwrap_or("");
    let known = ENDPOINTS.into_iter().find(|e| *e == first);
    known.unwrap_or("other")
}

/// A client's request id goes into logs and headers, so only plain ones.
fn sane_id(id: &str) -> bool {
    let plain = |b: u8| b.is_ascii_alphanumeric() || b"-_.".contains(&b);
    (1..=64).contains(&id.len()) && id.bytes().all(plain)
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

fn item(id: u64, row: &Row) -> Item {
    Item::new(id, row.value.len() as u64, row.cost_us)
}

impl CacheService {
    /// Build the service.
    pub fn new(cfg: &ServiceConfig) -> Self {
        // About 29 KB per item in this catalogue.
        let expected = (cfg.memory_bytes / 29_000) as usize;
        let policy = cfg.policy.build(cfg.memory_bytes, expected);
        CacheService {
            cache: RwLock::new(TieredCache::new(policy, cfg.flash)),
            db: Database::new(cfg.wait_for_db),
            started: Instant::now(),
            clock_offset_us: AtomicU64::new(0),
            sources: Default::default(),
            stale_fills: AtomicU64::new(0),
            requests: Mutex::default(),
            latency: Histogram::default(),
            next_request: AtomicU64::new(0),
            logs: Mutex::default(),
            log_to_stderr: AtomicBool::new(false),
        }
    }

    /// The database behind the cache.
    pub fn db(&self) -> &Database {
        &self.db
    }

    /// Also write every log line to standard error.
    pub fn log_to_stderr(&self) {
        self.log_to_stderr.store(true, Ordering::Relaxed);
    }

    /// The last [`LOG_LINES_KEPT`] log lines, oldest first.
    pub fn recent_logs(&self) -> Vec<String> {
        lock(&self.logs).iter().cloned().collect()
    }

    fn shared(&self) -> RwLockReadGuard<'_, TieredCache<Arc<Row>>> {
        self.cache.read().unwrap_or_else(PoisonError::into_inner)
    }

    fn exclusive(&self) -> RwLockWriteGuard<'_, TieredCache<Arc<Row>>> {
        self.cache.write().unwrap_or_else(PoisonError::into_inner)
    }

    fn now_us(&self) -> u64 {
        self.started.elapsed().as_micros() as u64 + self.clock_offset_us.load(Ordering::Relaxed)
    }

    /// Read an item through memory, flash and the database.
    pub fn read(&self, id: u64) -> Option<(Arc<Row>, Source)> {
        let (row, source) = self.find(id)?;
        let s = &self.sources[source as usize];
        s.reads.fetch_add(1, Ordering::Relaxed);
        s.bytes.fetch_add(row.value.len() as u64, Ordering::Relaxed);
        s.cost_us.fetch_add(row.cost_us, Ordering::Relaxed);
        Some((row, source))
    }

    fn find(&self, id: u64) -> Option<(Arc<Row>, Source)> {
        let found = self.shared().lookup(id);
        if let Lookup::Hit { value, exclusive } = found {
            if exclusive {
                self.exclusive().promote(id);
            }
            return Some((value, Source::Memory));
        }
        let from_flash = self.exclusive().flash_get(id, self.now_us());
        if let Some(row) = from_flash {
            return Some((row, Source::Flash));
        }
        // No lock while the database works: a slow query must not stop
        // everyone else's hits.
        let row = self.db.read(id)?;
        self.store(id, &row);
        Some((row, Source::Database))
    }

    /// Cache a row read from the database, unless it was replaced since.
    ///
    /// This cache has no TTL, so one old row stored after a write would be
    /// served until it is evicted. The version check and [`Self::write`]'s
    /// removal both run under the exclusive lock, after the database write,
    /// so one of them always catches it.
    pub fn store(&self, id: u64, row: &Arc<Row>) {
        let now = self.now_us();
        let mut cache = self.exclusive();
        if self.db.version(id) == row.version {
            cache.fill(item(id, row), row.clone(), now);
        } else {
            self.stale_fills.fetch_add(1, Ordering::Relaxed);
        }
    }

    /// Write an item: the database first, then drop it from both tiers.
    pub fn write(&self, id: u64, value: String, cost_us: Option<u64>) -> Option<Arc<Row>> {
        let row = self.db.write(id, value, cost_us)?;
        self.exclusive().invalidate(id);
        Some(row)
    }

    /// This service as an HTTP handler: request id, latency, one log line.
    pub fn handler(self: Arc<Self>) -> Handler {
        Arc::new(move |req| {
            let given = header(&req.headers, "x-request-id").filter(|id| sane_id(id));
            let id = match given {
                Some(id) => id.to_string(),
                None => format!(
                    "req-{}",
                    self.next_request.fetch_add(1, Ordering::Relaxed) + 1
                ),
            };
            let started = Instant::now();
            let resp = self.handle(req);
            let us = started.elapsed().as_micros() as u64;
            self.latency.observe(us);
            let label = (endpoint(&req.path), resp.status);
            *lock(&self.requests).entry(label).or_insert(0) += 1;
            self.log(&id, req, &resp, us);
            resp.with("x-request-id", &id)
        })
    }

    fn log(&self, id: &str, req: &Request, resp: &Response, us: u64) {
        let ts = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_or(0, |d| d.as_millis());
        let line = format!(
            "{{\"ts_ms\":{ts},\"level\":\"{}\",\"msg\":\"request\",\"request_id\":\"{id}\",\"method\":{},\"path\":{},\"source\":\"{}\",\"status\":{},\"duration_us\":{us}}}",
            if resp.status < 400 { "info" } else { "warn" },
            json_string(&req.method),
            json_string(&req.path),
            header(&resp.headers, "x-cache-source").unwrap_or("none"),
            resp.status,
        );
        if self.log_to_stderr.load(Ordering::Relaxed) {
            // Not `eprintln!`: it panics when nobody reads standard error any
            // more, and a lost log line must not cost the client its answer.
            let _ = writeln!(std::io::stderr(), "{line}");
        }
        let mut logs = lock(&self.logs);
        logs.push_back(line);
        if logs.len() > LOG_LINES_KEPT {
            logs.pop_front();
        }
    }

    /// Route one request (no socket needed).
    pub fn handle(&self, req: &Request) -> Response {
        let path: Vec<&str> = req.path.split('/').skip(1).collect();
        match (req.method.as_str(), &path[..]) {
            ("GET", ["health"]) => Response::json(200, "{\"status\":\"ok\"}".into()),
            ("GET", ["metrics"]) => {
                Response::new(200, "text/plain; version=0.0.4", self.render_metrics())
            }
            ("GET", ["policy"]) => self.describe_policy(),
            ("GET" | "PUT", ["items", id]) | ("GET", ["inspect", id]) => {
                let Ok(id) = id.parse() else {
                    return Response::error(400, "the id must be a whole number");
                };
                match (req.method.as_str(), path[0]) {
                    ("PUT", _) => self.put_item(id, req),
                    (_, "items") => self.get_item(id),
                    _ => self.inspect(id),
                }
            }
            ("POST", ["admin", "flash", action @ ("fail" | "recover")]) => self.flash_admin(action),
            ("POST", ["admin", "clock", "advance"]) => self.advance_clock(req),
            (_, ["items", _]) => not_allowed("GET, PUT"),
            (_, ["health" | "metrics" | "policy"] | ["inspect", _]) => not_allowed("GET"),
            (_, ["admin", "flash", "fail" | "recover"] | ["admin", "clock", "advance"]) => {
                not_allowed("POST")
            }
            _ => Response::error(404, "no such endpoint"),
        }
    }

    fn get_item(&self, id: u64) -> Response {
        let Some((row, source)) = self.read(id) else {
            return Response::error(404, "no such item");
        };
        Response::new(200, "text/plain; charset=utf-8", row.value.clone())
            .with("x-cache-source", SOURCES[source as usize].1)
            .with("x-item-version", &row.version.to_string())
            .with("x-rebuild-cost-us", &row.cost_us.to_string())
    }

    fn put_item(&self, id: u64, req: &Request) -> Response {
        let value = String::from_utf8(req.body.clone()).unwrap_or_default();
        if value.is_empty() {
            return Response::error(400, "the value must be non-empty UTF-8 text");
        }
        let cost_us = match req.param("cost_us").map(str::parse) {
            None => None,
            Some(Ok(us)) if us <= MAX_COST_US => Some(us),
            _ => {
                let limit = "cost_us must be a whole number of at most 60000000";
                return Response::error(400, limit);
            }
        };
        match self.write(id, value, cost_us) {
            Some(row) => Response::json(
                200,
                format!(
                    "{{\"id\":{id},\"version\":{},\"size\":{},\"cost_us\":{}}}",
                    row.version,
                    row.value.len(),
                    row.cost_us
                ),
            ),
            None => Response::error(404, "no such item"),
        }
    }

    fn inspect(&self, id: u64) -> Response {
        if !self.db.exists(id) {
            return Response::error(404, "no such item");
        }
        let (memory, flash) = self.shared().holds(id);
        let version = self.db.version(id);
        Response::json(
            200,
            format!(
                "{{\"id\":{id},\"memory\":{memory},\"flash\":{flash},\"db_version\":{version}}}"
            ),
        )
    }

    fn describe_policy(&self) -> Response {
        let cache = self.shared();
        let p = cache.policy();
        let queues: Vec<String> = p
            .queues()
            .iter()
            .map(|q| format!("{{\"name\":\"{}\",\"items\":{}}}", q.name, q.items.len()))
            .collect();
        Response::json(
            200,
            format!(
                "{{\"policy\":\"{}\",\"capacity_bytes\":{},\"used_bytes\":{},\"items\":{},\"queues\":[{}]}}",
                p.name(),
                p.capacity(),
                p.used(),
                p.len(),
                queues.join(",")
            ),
        )
    }

    fn flash_admin(&self, action: &str) -> Response {
        let mut cache = self.exclusive();
        let Some(flash) = cache.flash_mut() else {
            return Response::error(409, "this service runs without a flash tier");
        };
        if action == "fail" {
            flash.fail();
        } else {
            flash.recover();
        }
        Response::json(200, format!("{{\"flash_up\":{}}}", flash.is_up()))
    }

    fn advance_clock(&self, req: &Request) -> Response {
        let ms = req.number("ms").unwrap_or(u64::MAX);
        let moved = |offset: u64| {
            let sum = ms.checked_mul(1_000)?.checked_add(offset)?;
            (sum <= MAX_ADVANCE_US).then_some(sum)
        };
        // Newer Rust calls it `try_update`, a name that 1.82 does not have.
        #[allow(deprecated)]
        let done = (self.clock_offset_us).fetch_update(Ordering::Relaxed, Ordering::Relaxed, moved);
        match done {
            Ok(_) => Response::json(200, format!("{{\"advanced_ms\":{ms}}}")),
            Err(_) => Response::error(
                400,
                "ms must be a whole number, and all calls together at most ten years",
            ),
        }
    }

    /// The metrics page.
    pub fn render_metrics(&self) -> String {
        let cache = self.shared();
        let t = cache.stats();
        let p = cache.policy();
        let per_source = |f: fn(&PerSource) -> &AtomicU64| {
            SOURCES.map(|(s, name)| {
                let v = f(&self.sources[s as usize]).load(Ordering::Relaxed);
                (format!("source=\"{name}\""), v)
            })
        };
        let cost = per_source(|s| &s.cost_us);
        let seconds = |us: u64| us as f64 / 1e6;
        let mut page = Page::default();
        page.family(
            "cae_reads_total",
            "counter",
            "Reads of existing items by the tier that answered.",
            &per_source(|s| &s.reads),
        )
        .family(
            "cae_read_bytes_total",
            "counter",
            "Bytes of values returned, by the tier that answered.",
            &per_source(|s| &s.bytes),
        )
        .family(
            "cae_db_seconds_total",
            "counter",
            "Database time: spent on misses, and saved by hits.",
            &[
                ("result=\"spent\"".to_string(), seconds(cost[2].1)),
                ("result=\"saved\"".to_string(), seconds(cost[0].1 + cost[1].1)),
            ],
        )
        .family(
            "cae_hit_locks_total",
            "counter",
            "Lock acquisitions for memory hits: every hit takes the shared side, a reordering policy the exclusive side too.",
            &[
                ("mode=\"shared\"".to_string(), t.memory_hits),
                ("mode=\"exclusive\"".to_string(), t.exclusive_hits),
            ],
        )
        .single(
            "cae_hit_counter_writes_total",
            "counter",
            "Memory hits that wrote a visited bit or frequency counter.",
            t.counter_writes,
        )
        .single(
            "cae_evictions_total",
            "counter",
            "Items that left memory, or were refused, for lack of room.",
            t.evictions,
        )
        .single(
            "cae_eviction_search_steps_total",
            "counter",
            "Queue steps spent looking for victims.",
            p.search_steps(),
        )
        .family(
            "cae_memory_bytes",
            "gauge",
            "Memory tier: bytes used and the budget.",
            &[
                ("kind=\"used\"".to_string(), p.used()),
                ("kind=\"capacity\"".to_string(), p.capacity()),
            ],
        )
        .single("cae_memory_items", "gauge", "Items in memory.", p.len())
        .single(
            "cae_stale_fills_refused_total",
            "counter",
            "Rows not cached because a write replaced them during the read.",
            self.stale_fills.load(Ordering::Relaxed),
        );
        if let Some(f) = cache.flash() {
            let offers = Offer::ALL.map(|o| (format!("result=\"{}\"", o.as_str()), f.offers(o)));
            page.single(
                "cae_flash_up",
                "gauge",
                "1 if the flash tier answers.",
                u8::from(f.is_up()),
            )
            .single("cae_flash_used_bytes", "gauge", "Bytes in flash.", f.used())
            .single(
                "cae_flash_written_bytes_total",
                "counter",
                "Bytes written to flash: device wear.",
                f.written_bytes(),
            )
            .family(
                "cae_flash_offers_total",
                "counter",
                "Items that left memory, by what flash did with them.",
                &offers,
            );
        }
        let requests: Vec<(String, u64)> = lock(&self.requests)
            .iter()
            .map(|((e, s), n)| (format!("endpoint=\"{e}\",status=\"{s}\""), *n))
            .collect();
        page.family(
            "cae_http_requests_total",
            "counter",
            "HTTP requests by endpoint and status.",
            &requests,
        )
        .histogram(
            "cae_request_duration_seconds",
            "Time to handle a request.",
            &self.latency,
        )
        .finish()
    }
}

fn not_allowed(allow: &str) -> Response {
    Response::error(405, "method not allowed").with("allow", allow)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::metrics::read_metric;

    fn service(policy: PolicyKind) -> CacheService {
        CacheService::new(&ServiceConfig {
            policy,
            ..ServiceConfig::default()
        })
    }

    fn call(s: &CacheService, method: &str, target: &str, body: &str) -> Response {
        let head = format!(
            "{method} {target} HTTP/1.1\r\ncontent-length: {}\r\n\r\n",
            body.len()
        );
        s.handle(&crate::http::read_request((head + body).as_bytes()).unwrap())
    }

    fn source(r: &Response) -> &str {
        header(&r.headers, "x-cache-source").unwrap_or("none")
    }

    #[test]
    fn a_second_read_comes_from_memory_and_a_write_drops_it() {
        let s = service(PolicyKind::Sieve);
        assert_eq!(source(&call(&s, "GET", "/items/42", "")), "db");
        assert_eq!(source(&call(&s, "GET", "/items/42", "")), "memory");
        let w = call(&s, "PUT", "/items/42?cost_us=1234", "hello");
        assert_eq!(
            w.body,
            "{\"id\":42,\"version\":2,\"size\":5,\"cost_us\":1234}"
        );
        let r = call(&s, "GET", "/items/42", "");
        assert_eq!((source(&r), r.body.as_str()), ("db", "hello"));
        assert_eq!(header(&r.headers, "x-item-version"), Some("2"));
        assert_eq!(header(&r.headers, "x-rebuild-cost-us"), Some("1234"));
        assert_eq!(
            call(&s, "GET", "/inspect/42", "").body,
            "{\"id\":42,\"memory\":true,\"flash\":false,\"db_version\":2}"
        );
    }

    #[test]
    fn every_error_has_its_status() {
        let s = service(PolicyKind::Lru);
        for (method, target, body, status) in [
            ("GET", "/items/abc", "", 400),
            ("GET", "/inspect/-1", "", 400),
            ("GET", "/items/0", "", 404),
            ("GET", "/inspect/0", "", 404),
            ("GET", "/inspect/20001", "", 404),
            ("PUT", "/items/99999999", "x", 404),
            ("PUT", "/items/1", "", 400),
            ("PUT", "/items/1?cost_us=abc", "x", 400),
            ("PUT", "/items/1?cost_us=-5", "x", 400),
            ("PUT", "/items/1?cost_us", "x", 400),
            ("PUT", "/items/1?cost_us=60000001", "x", 400),
            ("DELETE", "/items/1", "", 405),
            ("POST", "/health", "", 405),
            ("PUT", "/inspect/1", "", 405),
            ("GET", "/admin/flash/fail", "", 405),
            ("POST", "/admin/clock/advance", "", 400),
            ("POST", "/admin/clock/advance?ms=999999999999999", "", 400),
            ("POST", "/admin/nothing", "", 404),
            ("GET", "/", "", 404),
        ] {
            let r = call(&s, method, target, body);
            assert_eq!(r.status, status, "{method} {target}");
            assert_eq!(
                header(&r.headers, "allow").is_some(),
                status == 405,
                "{method} {target}"
            );
        }
        assert_eq!(s.db().version(1), 1, "a refused write changes nothing");
        assert_eq!(
            call(&s, "PUT", "/items/1?cost_us=60000000", "x").status,
            200
        );
        let none = CacheService::new(&ServiceConfig {
            flash: None,
            ..ServiceConfig::default()
        });
        assert_eq!(call(&none, "POST", "/admin/flash/fail", "").status, 409);
        assert!(!none.render_metrics().contains("cae_flash"));
    }

    #[test]
    fn metrics_split_database_time_into_spent_and_saved() {
        let s = service(PolicyKind::Lru);
        call(&s, "PUT", "/items/1?cost_us=2000000", "slow");
        for _ in 0..4 {
            call(&s, "GET", "/items/1", "");
        }
        let m = s.render_metrics();
        assert_eq!(read_metric(&m, "cae_db_seconds_total", "spent"), 2.0);
        assert_eq!(read_metric(&m, "cae_db_seconds_total", "saved"), 6.0);
        assert_eq!(read_metric(&m, "cae_read_bytes_total", "memory"), 12.0);
        assert_eq!(read_metric(&m, "cae_hit_locks_total", "exclusive"), 3.0);
        assert_eq!(read_metric(&m, "cae_memory_items", ""), 1.0);
    }

    #[test]
    fn the_policy_page_lists_the_queues() {
        let s = service(PolicyKind::S3Fifo);
        call(&s, "GET", "/items/3", "");
        let body = call(&s, "GET", "/policy", "").body;
        assert!(body.starts_with("{\"policy\":\"s3-fifo\",\"capacity_bytes\":8000000,"));
        assert!(body.contains("{\"name\":\"small\",\"items\":1},{\"name\":\"main\",\"items\":0}"));
    }

    #[test]
    fn labels_and_request_ids_are_restricted() {
        assert_eq!(
            (endpoint("/items/7"), endpoint("/x/items")),
            ("items", "other")
        );
        assert!(sane_id("a-B_1.c"));
        assert!(!sane_id("") && !sane_id("a b") && !sane_id(&"x".repeat(65)));
    }
}
