//! One test per bug that is easy to reintroduce. Each name says the bug.
//!
//! Author: Animesh Kumar Dubey

use bulkhead::bulkhead::{Admit, Bulkhead, Reason, Sample, TenantLimiter};
use bulkhead::global::{local_limit, stale_local_overshoot, VersionedStore};
use bulkhead::http::Request;
use bulkhead::limit::{erlang_b, size_for_blocking, AimdLimit, FixedLimit, GradientLimit, Limit};
use bulkhead::loadtest::metric_sum;
use bulkhead::semaphore::{Rejection, Semaphore};
use bulkhead::server::{Gateway, GatewayConfig, MAX_PLACED_TENANTS};
use bulkhead::shard::{binomial, ShuffleSharder};
use bulkhead::sim::{
    limiter_phases, simulate, simulate_limiter, standard_configs, standard_workload, Isolation,
};
use bulkhead::threadpool::ThreadPoolBulkhead;
use std::sync::{mpsc, Arc, Barrier};
use std::thread;
use std::time::Duration;

fn get(path: &str, query: &[(&str, &str)]) -> Request {
    Request {
        method: "GET".into(),
        path: path.into(),
        query: query
            .iter()
            .map(|(k, v)| (k.to_string(), v.to_string()))
            .collect(),
        headers: Vec::new(),
        body: Vec::new(),
    }
}

fn post(path: &str, query: &[(&str, &str)]) -> Request {
    Request {
        method: "POST".into(),
        ..get(path, query)
    }
}

fn wait_until(mut pred: impl FnMut() -> bool) {
    for _ in 0..2_000 {
        if pred() {
            return;
        }
        thread::sleep(Duration::from_millis(5));
    }
    panic!("condition never held");
}

/// Bug: a newcomer arriving just after a release grabs the free permit
/// before the queued caller is woken, so a queued call can starve.
#[test]
fn regression_queued_call_overtaken_by_newcomer() {
    // Single-threaded bulkhead: a release hands the permit to the queue.
    let mut b: Bulkhead<&str> = Bulkhead::new("c", Box::new(FixedLimit(1)), 2);
    assert!(matches!(b.try_acquire("first"), Admit::Run(_)));
    assert!(matches!(b.try_acquire("queued"), Admit::Queued));
    assert_eq!(b.release(None), vec!["queued"]);
    assert!(
        matches!(b.try_acquire("newcomer"), Admit::Queued),
        "a newcomer joins the back"
    );

    // Thread-safe semaphore: between the release and the waiter waking up,
    // a newcomer that will not wait must be refused, not served.
    let sem = Semaphore::new("c", Box::new(FixedLimit(1)), 4);
    let held = sem.acquire(Duration::ZERO).ok().unwrap();
    let (tx, rx) = mpsc::channel();
    let s2 = sem.clone();
    let waiter = thread::spawn(move || {
        let p = s2.acquire(Duration::from_secs(30)).ok().unwrap();
        rx.recv().unwrap();
        drop(p);
    });
    wait_until(|| sem.snapshot().waiting == 1);
    // Release and try at once, holding nothing in between.
    drop(held);
    match sem.acquire(Duration::ZERO) {
        Err(Rejection(Reason::Full)) => {}
        Ok(_) => {
            // Only legal if the waiter already got its permit and finished,
            // which it cannot: it is blocked on `rx`.
            panic!("newcomer overtook the queued caller");
        }
        Err(other) => panic!("unexpected {other:?}"),
    }
    wait_until(|| sem.snapshot().in_flight == 1 && sem.snapshot().waiting == 0);
    tx.send(()).unwrap();
    waiter.join().unwrap();
}

/// Bug: a caller that gave up waiting is still handed a permit later, and
/// the permit is never returned (nobody is there to finish the call).
#[test]
fn regression_expired_waiter_still_gets_a_permit() {
    let mut b: Bulkhead<(&str, bool)> = Bulkhead::new("c", Box::new(FixedLimit(1)), 4);
    assert!(matches!(b.try_acquire(("running", true)), Admit::Run(_)));
    assert!(matches!(b.try_acquire(("gave up", false)), Admit::Queued));
    assert!(matches!(b.try_acquire(("still here", true)), Admit::Queued));
    let (run, dead) = b.release_where(None, |c| c.1);
    assert_eq!(run, vec![("still here", true)]);
    assert_eq!(dead, vec![("gave up", false)]);
    assert_eq!((b.in_flight(), b.queued(), b.stats().expired), (1, 0, 1));

    let sem = Semaphore::new("c", Box::new(FixedLimit(1)), 4);
    let held = sem.acquire(Duration::ZERO).ok().unwrap();
    let r = sem.acquire(Duration::from_millis(20));
    assert!(matches!(r, Err(Rejection(Reason::QueueTimeout))));
    let s = sem.snapshot();
    assert_eq!(
        (s.waiting, s.rejected_timeout),
        (0, 1),
        "the expired ticket left the queue"
    );
    drop(held);
    assert_eq!(sem.snapshot().in_flight, 0);
    assert!(
        sem.acquire(Duration::ZERO).is_ok(),
        "the permit is free, not lost to a ghost"
    );
}

/// Bug: a call that panics while holding a permit never releases it, and
/// after `limit` panics the pool is closed for good.
#[test]
fn regression_permit_leaked_on_panic() {
    let sem = Semaphore::new("c", Box::new(FixedLimit(2)), 0);
    for _ in 0..5 {
        let s = sem.clone();
        let r = thread::spawn(move || {
            let _p = s.acquire(Duration::ZERO).ok().unwrap();
            panic!("dependency client blew up");
        })
        .join();
        assert!(r.is_err());
    }
    assert_eq!(sem.snapshot().in_flight, 0);

    let pool = ThreadPoolBulkhead::new("payments", 1, 0);
    let bad = pool.submit(|| -> u32 { panic!("job blew up") }).unwrap();
    assert!(bad.recv().is_err(), "the panicking job sends no result");
    wait_until(|| pool.stats().active == 0);
    let good = pool
        .submit(|| 7)
        .expect("the worker survived and the slot came back");
    assert_eq!(good.recv().unwrap(), 7);
}

/// Bug: feeding timeouts into the gradient limit's long average. After a
/// few hundred timeouts "every call takes the whole timeout" is the new
/// normal, the gradient returns to 1, and the limit grows back while every
/// call fails.
#[test]
fn regression_gradient_learns_timeouts_as_normal() {
    let mut g = GradientLimit::new(20, 1, 200, 200_000);
    for _ in 0..1_000 {
        let n = g.limit();
        g.on_sample(10_000, n, false);
    }
    let (_, long_before) = g.averages();
    for _ in 0..3_000 {
        let n = g.limit();
        g.on_sample(200_000, n, true);
    }
    let (_, long_after) = g.averages();
    assert_eq!(
        g.limit(),
        1,
        "the limit stays at its floor while every call times out"
    );
    assert_eq!(
        long_before, long_after,
        "timeouts are not learned as latency"
    );
    // Recovery: good calls grow it again.
    for _ in 0..500 {
        let n = g.limit();
        g.on_sample(10_000, n, false);
    }
    assert!(g.limit() > 10);
}

/// Bug: under a long overload the gradient limit's long average learns the
/// queueing latency as normal (the library's behaviour), the gradient goes
/// back to 1 and the limit drifts up until latency is as bad as with no
/// limit at all.
#[test]
fn regression_gradient_drifts_up_under_sustained_overload() {
    let phases = limiter_phases();
    let run = |slowdown: f64| {
        let mut g = GradientLimit::new(20, 1, 200, 200_000);
        g.congested_slowdown = slowdown;
        simulate_limiter(Box::new(g), &phases, 200, 11).0
    };
    let (ours, library) = (run(10.0), run(1.0));
    let overload = 1;
    assert!(ours[overload].p50_us < 20_000, "{:?}", ours[overload]);
    assert!(ours[overload].mean_limit < 40.0, "{:?}", ours[overload]);
    assert!(
        library[overload].p50_us > 4 * ours[overload].p50_us,
        "the drift this test pins"
    );
}

/// Bug: the tenant counter is incremented before the pool decides, and not
/// decremented when the pool rejects, so a tenant that was refused a few
/// times is capped forever.
#[test]
fn regression_tenant_cap_leaks_on_pool_rejection() {
    let mut cfg = GatewayConfig::default();
    for d in &mut cfg.deps {
        d.latency_ms = 0;
        d.max_waiting = 0;
        d.limit = 4;
    }
    cfg.call_timeout_ms = 30_000;
    let gw = Arc::new(Gateway::new(cfg));
    gw.handle(&post("/admin/hold", &[("dep", "c")]));
    let holders: Vec<_> = (0..4)
        .map(|i| {
            let gw = gw.clone();
            thread::spawn(move || {
                gw.handle(&get("/call/c", &[("tenant", &format!("h{i}"))]))
                    .status
            })
        })
        .collect();
    wait_until(|| {
        gw.pools_json()
            .contains("\"pool\":\"c\",\"kind\":\"fixed\",\"limit\":4,\"in_flight\":4")
    });
    for _ in 0..10 {
        assert_eq!(
            gw.handle(&get("/call/c", &[("tenant", "unlucky")])).status,
            503
        );
    }
    gw.handle(&post("/admin/release", &[("dep", "c")]));
    for h in holders {
        assert_eq!(h.join().unwrap(), 200);
    }
    // The cap is 2 of 4; ten pool rejections must not count against it.
    for _ in 0..3 {
        assert_eq!(
            gw.handle(&get("/call/c", &[("tenant", "unlucky")])).status,
            200
        );
    }
    // The library-level guard: leave() after a refused enter is a no-op.
    let mut t: TenantLimiter<&str> = TenantLimiter::new(0.5);
    assert!(t.try_enter(&"x", 2));
    assert!(!t.try_enter(&"x", 2));
    t.leave(&"x");
    t.leave(&"x");
    assert_eq!(t.held(&"x"), 0);
}

/// Bug: a shared limit updated with read-then-write (last writer wins):
/// two instances both see 39 of 40, both write 40, and 41 calls run.
#[test]
fn regression_lost_update_without_compare_and_set() {
    let store = VersionedStore::new();
    store.write(39);
    let (n_a, v_a) = store.read();
    let (n_b, v_b) = store.read();
    assert!(
        store.compare_and_set(v_b, n_b + 1).is_ok(),
        "B takes the last permit"
    );
    let err = store.compare_and_set(v_a, n_a + 1).unwrap_err();
    assert_eq!(
        err.current,
        v_a + 1,
        "A's stale write is refused, so A must re-read"
    );
    assert_eq!(store.read().0, 40);
    // Local limits: the stale instance count is the other way to overshoot.
    assert_eq!(local_limit(40, 4), 10);
    assert_eq!(stale_local_overshoot(40, 4, 8), 80);
}

/// Bug: the shard is computed with a per-process random hasher (Rust's
/// default `HashMap` hasher), so two routers, or one router after a
/// restart, send the same tenant to different workers.
#[test]
fn regression_shuffle_shard_changes_between_routers() {
    let (a, b) = (ShuffleSharder::new(8, 2, 7), ShuffleSharder::new(8, 2, 7));
    for t in 0..1_000 {
        let tenant = format!("tenant-{t}");
        let s = a.shard(&tenant);
        assert_eq!(s, b.shard(&tenant));
        assert_eq!(s.len(), 2);
        assert!(s[0] < s[1] && s[1] < 8, "{s:?}: distinct and sorted");
    }
    // Pinned value, so a change of hash function is caught too.
    assert_eq!(a.shard("tenant-0"), vec![3, 7]);
}

/// Bug: admission checks "queue length < max" and "workers busy" in two
/// steps, so concurrent submits slip past both and the pool holds more
/// than `workers + queue` jobs.
#[test]
fn regression_threadpool_admits_more_than_workers_plus_queue() {
    let pool = Arc::new(ThreadPoolBulkhead::new("payments", 2, 3));
    let (gate_tx, gate_rx) = mpsc::channel::<()>();
    let gate = Arc::new(std::sync::Mutex::new(gate_rx));
    let barrier = Arc::new(Barrier::new(16));
    let accepted: usize = (0..16)
        .map(|_| {
            let (pool, gate, barrier) = (pool.clone(), gate.clone(), barrier.clone());
            thread::spawn(move || {
                barrier.wait();
                pool.submit(move || {
                    let _ = gate.lock().unwrap().recv();
                })
                .is_ok() as usize
            })
        })
        .collect::<Vec<_>>()
        .into_iter()
        .map(|h| h.join().unwrap())
        .sum();
    assert_eq!(accepted, 5, "exactly workers + queue");
    assert_eq!(pool.stats().rejected, 11);
    for _ in 0..accepted {
        gate_tx.send(()).unwrap();
    }
    wait_until(|| pool.stats().completed == 5);
}

/// Bug: the pool sends a job's result before it frees the job's slot, so a
/// caller that has its answer and submits the next job at once is refused by
/// a pool with nothing to do.
#[test]
fn regression_threadpool_refuses_the_next_job_of_an_answered_caller() {
    let pool = ThreadPoolBulkhead::new("payments", 1, 0);
    for i in 0..20_000 {
        let rx = pool
            .submit(move || i)
            .unwrap_or_else(|_| panic!("job {i} refused by an idle pool"));
        assert_eq!(rx.recv().unwrap(), i);
    }
    assert_eq!(pool.stats().rejected, 0);
}

/// Bug: every adaptive limit may grow to the worker's whole thread count.
/// In a long overload the limits of A and B both get there, and from then on
/// nothing separates the dependencies: when A turns slow its calls take every
/// thread and B and C go down with it.
#[test]
fn regression_adaptive_limits_climb_to_the_whole_thread_count() {
    let mut w = standard_workload();
    // The flood starts at 5 s as usual, but it is A that turns slow, at 12 s.
    w.slow_dep = 0;
    w.slow_from_ms = 12_000;
    let configs = standard_configs(&w);
    let (fixed, adaptive) = (simulate(&w, &configs[1]), simulate(&w, &configs[2]));
    let sizes = fixed.limits_w0[0];
    assert_eq!(sizes.iter().sum::<usize>(), w.threads);
    for l in &adaptive.limits_w0 {
        assert!((0..3).all(|d| l[d] <= sizes[d]), "{l:?} above {sizes:?}");
    }
    assert_eq!(
        adaptive.rejected_attempts[3], 0,
        "a pool with room always finds a thread"
    );
    // The second in which A turns slow: the other two keep working.
    assert!(fixed.timeline[12] > 75.0, "{:?}", fixed.timeline);
    assert!(adaptive.timeline[12] > 75.0, "{:?}", adaptive.timeline);
    // The same run with the bug: the shared thread cap is all that is left.
    let mut buggy = configs[2].clone();
    buggy.isolation = Isolation::Adaptive {
        initial: 10,
        max: [w.threads; 3],
    };
    let buggy = simulate(&w, &buggy);
    assert!(buggy.limits_w0.iter().any(|l| l[0] == w.threads));
    assert!(buggy.rejected_attempts[3] > 0);
    assert!(buggy.timeline[12] < 25.0, "{:?}", buggy.timeline);
}

/// Bug: `GET /route` remembers every tenant name it is asked about, so made-up
/// names fill the memory of the cell directory.
#[test]
fn regression_made_up_tenant_names_fill_the_cell_directory() {
    let gw = Gateway::new(GatewayConfig::default());
    let route = |name: &str| gw.handle(&get("/route", &[("tenant", name)])).body;
    let first = route("tenant-0");
    for i in 1..MAX_PLACED_TENANTS {
        route(&format!("tenant-{i}"));
    }
    let late = route("one-too-many");
    assert!(late.contains("\"cell\":null,\"cell_workers\":[]"), "{late}");
    assert!(late.contains("\"shard\":["), "the shard needs no memory");
    assert_eq!(route("tenant-0"), first, "known tenants keep their cell");
}

/// Bug: the raw path is used as a metric label, so a scanner creates one
/// time series per URL it tries and the metrics backend falls over.
#[test]
fn regression_unbounded_metric_labels_from_random_paths() {
    let gw = Arc::new(Gateway::new(GatewayConfig::default()));
    let h = gw.clone().handler();
    for i in 0..50 {
        h(&get(&format!("/wp-admin/{i}.php"), &[]));
    }
    let text = gw.render_metrics();
    assert!(!text.contains("wp-admin"));
    assert!(text.contains("bulkhead_http_requests_total{endpoint=\"other\",status=\"404\"} 50\n"));
}

/// Bug: when an adaptive limit drops below the calls already running, the
/// excess calls are cancelled (or the counter goes negative). Calls in
/// flight must finish; new ones wait until in-flight is under the limit.
#[test]
fn regression_adaptive_limit_below_in_flight_cancels_nothing() {
    let mut b: Bulkhead<u32> = Bulkhead::new("c", Box::new(AimdLimit::new(10, 1, 100, 1_000)), 0);
    for i in 0..10 {
        assert!(matches!(b.try_acquire(i), Admit::Run(_)));
    }
    // One timeout: 10 * 0.9 = 9.
    b.release(Some(Sample {
        rtt_us: 5_000,
        dropped: true,
    }));
    assert_eq!((b.limit(), b.in_flight()), (9, 9));
    assert!(matches!(
        b.try_acquire(99),
        Admit::Rejected(99, Reason::Full)
    ));
    // Three more timeouts: 9 -> 8.1 -> 7.29 -> 6.56; in flight 6.
    for _ in 0..3 {
        b.release(Some(Sample {
            rtt_us: 5_000,
            dropped: true,
        }));
    }
    assert_eq!((b.limit(), b.in_flight()), (6, 6));
    assert!(matches!(b.try_acquire(100), Admit::Rejected(..)));
    b.release(None);
    assert!(matches!(b.try_acquire(101), Admit::Run(101)));
}

/// Bug: a rejected call is counted under `outcome="ok"` (the handler
/// returned without an error), so the success-rate SLI looks perfect while
/// the bulkhead refuses half the traffic.
#[test]
fn regression_rejected_call_counted_as_success_in_metrics() {
    let mut cfg = GatewayConfig::default();
    for d in &mut cfg.deps {
        d.latency_ms = 0;
        d.max_waiting = 0;
    }
    cfg.tenant_share = 0.25;
    cfg.call_timeout_ms = 30_000;
    let gw = Arc::new(Gateway::new(cfg));
    gw.handle(&post("/admin/hold", &[("dep", "c")]));
    // c has 8 permits, a tenant may hold 2.
    let holders: Vec<_> = (0..2)
        .map(|_| {
            let gw = gw.clone();
            thread::spawn(move || gw.handle(&get("/call/c", &[("tenant", "noisy")])).status)
        })
        .collect();
    wait_until(|| {
        gw.render_metrics()
            .contains("bulkhead_pool_in_flight{pool=\"c\"} 2\n")
    });
    assert_eq!(
        gw.handle(&get("/call/c", &[("tenant", "noisy")])).status,
        429
    );
    gw.handle(&post("/admin/release", &[("dep", "c")]));
    for h in holders {
        assert_eq!(h.join().unwrap(), 200);
    }
    let text = gw.render_metrics();
    assert_eq!(
        metric_sum(&text, "bulkhead_calls_total", "outcome=\"ok\""),
        2
    );
    assert_eq!(
        metric_sum(&text, "bulkhead_calls_total", "outcome=\"rejected\""),
        1
    );
    assert_eq!(
        metric_sum(&text, "bulkhead_rejections_total", "reason=\"tenant_cap\""),
        1
    );
}

/// Bug: Erlang B computed from factorials overflows to NaN or infinity for
/// a pool of a few hundred slots, and sizing returns nonsense.
#[test]
fn regression_erlang_b_overflows_for_big_pools() {
    let b = erlang_b(1_000.0, 1_100);
    assert!(b.is_finite() && b > 0.0 && b < 1e-3, "{b}");
    let n = size_for_blocking(1_000.0, 0.001);
    assert!((1_000..1_100).contains(&n), "{n}");
    // And the shard count for a big fleet does not overflow either.
    assert_eq!(binomial(100, 5), 75_287_520);
    assert_eq!(binomial(60, 30), 118_264_581_564_861_424);
}
