//! Rate limiter → bulkhead → timeout → fallback on one request path, with a
//! health check that reports a saturated bulkhead.
//!
//! A product page endpoint:
//!
//! 1. the **rate limiter** turns away a client over its limit with 429 and a
//!    `retry-after-ms` header, before any work is done;
//! 2. the catalog call runs in the `catalog` **bulkhead** (two slots);
//! 3. it runs under the request **deadline** (1000 ms) with a 300 ms
//!    per-call timeout;
//! 4. a bulkhead rejection or a timeout is served by the **fallback** chain:
//!    the last good page for that product, else a generic page.
//!
//! The **health check** reports the saturated bulkhead as a non-critical
//! DOWN component, so readiness is DEGRADED (still 200) while the pool is full.
//!
//! The parts share state through `Rc<RefCell<..>>`: the fallback's primary
//! closure and the health check both need the bulkhead, as they would share
//! it through a dependency-injection container in a real service.
//!
//! Author: Animesh Kumar Dubey

use std::cell::{Cell, RefCell, RefMut};
use std::rc::Rc;

use designpatterns::microservices::apigateway::Response;
use designpatterns::microservices::bulkhead::{Bulkhead, BulkheadRegistry};
use designpatterns::microservices::fallback::FallbackChain;
use designpatterns::microservices::healthcheck::{CheckResult, HealthChecker, HealthStatus};
use designpatterns::microservices::ratelimiter::RateLimiter;
use designpatterns::microservices::timeout::{Clock, Deadline, ManualClock, SimulatedDownstream};

const REQUEST_BUDGET_MS: u64 = 1000;
const CATALOG_TIMEOUT_MS: u64 = 300;

/// The catalog backend: answers after `latency_ms`, counts real calls.
struct CatalogBackend {
    clock: ManualClock,
    latency_ms: Cell<u64>,
    calls: Cell<u32>,
}

struct ProductEndpoint<'a> {
    clock: ManualClock,
    backend: Rc<CatalogBackend>,
    limiter: RateLimiter<ManualClock>,
    bulkheads: Rc<RefCell<BulkheadRegistry>>,
    pages: FallbackChain<'a, String>,
    health: HealthChecker<'a, ManualClock>,
    /// The deadline of the request being handled (set per request).
    deadline: Rc<RefCell<Option<Deadline<ManualClock>>>>,
}

impl<'a> ProductEndpoint<'a> {
    fn new() -> Self {
        let clock = ManualClock::new(0);
        let backend = Rc::new(CatalogBackend {
            clock: clock.clone(),
            latency_ms: Cell::new(50),
            calls: Cell::new(0),
        });
        let mut registry = BulkheadRegistry::new();
        registry.register("catalog", 2, 0).unwrap();
        let bulkheads = Rc::new(RefCell::new(registry));
        let deadline: Rc<RefCell<Option<Deadline<ManualClock>>>> = Rc::default();

        let (b, d, bh) = (
            Rc::clone(&backend),
            Rc::clone(&deadline),
            Rc::clone(&bulkheads),
        );
        let pages = FallbackChain::new(move |product: &str| {
            let deadline = d.borrow();
            let deadline = deadline.as_ref().expect("set by handle");
            // Outer error: the bulkhead was full. Inner error: the call timed out.
            let mut registry = bh.borrow_mut();
            registry
                .get_mut("catalog")
                .map_err(|e| e.to_string())?
                .execute(|| {
                    deadline.call(
                        |timeout_ms| {
                            b.calls.set(b.calls.get() + 1);
                            let page = format!("page:{product}");
                            SimulatedDownstream::new(b.clock.clone(), b.latency_ms.get(), page)
                                .call(timeout_ms)
                        },
                        Some(CATALOG_TIMEOUT_MS),
                    )
                })
                .map_err(|e| e.to_string())?
                .map_err(|e| e.to_string())
        })
        .with_default(|| Ok::<_, String>("page:generic".to_string()));

        let mut health = HealthChecker::new(clock.clone(), 0);
        let watched = Rc::clone(&bulkheads);
        health
            .register("catalog-bulkhead", false, move || {
                let registry = watched.borrow();
                let b = registry.get("catalog").map_err(|e| e.to_string())?;
                let detail = format!("{}/{} active", b.active_count(), b.max_concurrent());
                Ok(if b.is_saturated() {
                    CheckResult::down(&format!("saturated: {detail}"))
                } else {
                    CheckResult::up(&detail)
                })
            })
            .unwrap();

        ProductEndpoint {
            limiter: RateLimiter::new(3, 1, clock.clone()).unwrap(),
            clock,
            backend,
            bulkheads,
            pages,
            health,
            deadline,
        }
    }

    /// The catalog bulkhead, borrowed out of the registry.
    fn catalog(&self) -> RefMut<'_, Bulkhead> {
        RefMut::map(self.bulkheads.borrow_mut(), |r| {
            r.get_mut("catalog").unwrap()
        })
    }

    fn handle(&mut self, api_key: &str, product: &str) -> Response {
        let decision = self.limiter.try_acquire(api_key).unwrap();
        if !decision.allowed {
            let mut r = Response::new(429, "rate limited");
            r.headers
                .insert("retry-after-ms".into(), decision.retry_after_ms.to_string());
            return r;
        }
        *self.deadline.borrow_mut() = Some(Deadline::new(self.clock.clone(), REQUEST_BUDGET_MS));
        match self.pages.get(product) {
            Ok(result) => {
                let mut r = Response::new(200, &result.value);
                r.headers
                    .insert("x-source".into(), result.source.as_str().into());
                r
            }
            Err(e) => Response::new(503, &e.to_string()),
        }
    }
}

fn source(r: &Response) -> &str {
    &r.headers["x-source"]
}

#[test]
fn healthy_path_serves_the_primary() {
    let mut e = ProductEndpoint::new();
    let r = e.handle("key-a", "sku-1");
    assert_eq!(
        (r.status, r.body.as_str(), source(&r)),
        (200, "page:sku-1", "primary")
    );
    assert_eq!(e.catalog().active_count(), 0, "the slot was given back");
    assert_eq!(e.health.readiness().status, HealthStatus::Up);
}

#[test]
fn slow_catalog_times_out_and_the_last_good_page_is_served() {
    let mut e = ProductEndpoint::new();
    e.handle("key-a", "sku-1");
    e.backend.latency_ms.set(5000);
    let started = e.clock.now_ms();
    let r = e.handle("key-a", "sku-1");
    assert_eq!((r.body.as_str(), source(&r)), ("page:sku-1", "cache"));
    assert_eq!(
        e.clock.now_ms() - started,
        CATALOG_TIMEOUT_MS,
        "waited only for the timeout"
    );
    assert_eq!(source(&e.handle("key-a", "sku-2")), "default");
}

#[test]
fn saturated_bulkhead_degrades_health_and_falls_back() {
    let mut e = ProductEndpoint::new();
    e.handle("key-a", "sku-1");
    // Two slow catalog calls from other requests are still in flight.
    e.catalog().acquire("in-flight-1").unwrap();
    e.catalog().acquire("in-flight-2").unwrap();
    let report = e.health.readiness();
    assert_eq!(
        (report.status, report.http_status),
        (HealthStatus::Degraded, 200)
    );
    assert_eq!(
        report.components["catalog-bulkhead"].details,
        "saturated: 2/2 active"
    );

    let calls_before = e.backend.calls.get();
    let r = e.handle("key-a", "sku-1");
    assert_eq!((r.status, source(&r)), (200, "cache"));
    assert_eq!(
        e.backend.calls.get(),
        calls_before,
        "rejected before reaching the backend"
    );
    assert_eq!(e.catalog().rejected_count(), 1);

    e.catalog().release("in-flight-1").unwrap();
    assert_eq!(e.health.readiness().status, HealthStatus::Up);
    assert_eq!(source(&e.handle("key-a", "sku-1")), "primary");
}

#[test]
fn rate_limited_client_gets_429_and_never_reaches_the_bulkhead() {
    let mut e = ProductEndpoint::new();
    for _ in 0..3 {
        assert_eq!(e.handle("key-a", "sku-1").status, 200);
    }
    let calls_before = e.backend.calls.get();
    e.clock.advance(1);
    let r = e.handle("key-a", "sku-1");
    assert_eq!(r.status, 429);
    // Three 50 ms backend calls plus 1 ms refilled 151 of the 1000 milli-tokens needed.
    assert_eq!(r.headers["retry-after-ms"], "849");
    assert_eq!(e.backend.calls.get(), calls_before);
    assert_eq!(
        e.handle("key-b", "sku-1").status,
        200,
        "another client is unaffected"
    );
}
