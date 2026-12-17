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
use crate::rng::Rng;
use crate::snowflake::{decompose, Snowflake, SnowflakeError};
use crate::ticket::{SegmentAllocator, TicketPair};
use crate::ulid::MonotonicUlid;
use crate::uuid::{Uuid, UuidV7Generator};
use std::sync::{Arc, Mutex, MutexGuard};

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
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    // A panic while holding a generator lock cannot leave it half-updated
    // in a way that repeats IDs (every update is a single assignment), so a
    // poisoned lock is safe to keep using.
    m.lock().unwrap_or_else(|p| p.into_inner())
}

impl IdService {
    /// Build the service; fails if the Snowflake node numbers are invalid.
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
        })
    }

    /// The ticket allocator, so tests (and an admin endpoint, if you add
    /// one) can take ticket servers down.
    pub fn tickets(&self) -> MutexGuard<'_, SegmentAllocator> {
        lock(&self.tickets)
    }

    /// This service as an HTTP handler for [`crate::http::Server`].
    pub fn handler(self: Arc<Self>) -> Handler {
        Arc::new(move |req: &Request| self.handle(req))
    }

    /// Route one request. Pure function of the request and the generators'
    /// state, so it can be unit-tested without sockets.
    pub fn handle(&self, req: &Request) -> Response {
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
            ["snowflake"] => self.many(req, |s| {
                lock(&s.snowflake)
                    .next_id()
                    .map(|id| id.to_string())
                    .map_err(Fail::from)
            }),
            ["snowflake", id] => self.explain(id),
            ["uuid", "v4"] => {
                self.many(req, |s| Ok(Uuid::new_v4(lock(&s.v4).as_mut()).to_string()))
            }
            ["uuid", "v7"] => self.many(req, |s| Ok(lock(&s.v7).next().to_string())),
            ["ulid"] => self.many(req, |s| {
                lock(&s.ulid)
                    .next()
                    .map(|u| u.to_string())
                    .map_err(|e| Fail::Other(e.to_string()))
            }),
            ["ticket"] => self.many(req, |s| {
                lock(&s.tickets)
                    .next_id()
                    .map(|id| id.to_string())
                    .map_err(|e| Fail::Down(e.to_string()))
            }),
            _ => Response::error(404, "no such endpoint"),
        }
    }

    fn many(&self, req: &Request, mut one: impl FnMut(&Self) -> Result<String, Fail>) -> Response {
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
}
