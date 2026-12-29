//! The deterministic scripts behind the regression golden files (the
//! lesson's worked examples).
//!
//! `cmd/golden` (`make golden`) writes their output to
//! `tests/regression/golden/`, `cmd/scenarios` prints it, and the regression
//! suite runs them again and compares. All three include this one file
//! (`#[path = ...] mod scenarios;`), so they can never drift apart.
//!
//! Author: Animesh Kumar Dubey

use bulkhead::bulkhead::{Admit, Bulkhead, TenantLimiter};
use bulkhead::global::{
    local_limit, stale_local_overshoot, GlobalSemaphore, NaiveGlobalSemaphore, VersionedStore,
};
use bulkhead::limit::{erlang_b, littles_law, size_for_blocking, FixedLimit, GradientLimit};
use bulkhead::rng::round_to;
use bulkhead::shard::{
    any_overlap, binomial, blast_radius, full_overlap, hash_mod_moves, overlap_distribution,
    CellRouter, ShuffleSharder,
};
use bulkhead::sim::{
    fixed_limits, limiter_phases, limiters, run_standard, simulate, simulate_limiter,
    simulate_pool, standard_configs, standard_workload, SimReport, PLANNED_BLOCKING, PLANNED_PEAK,
};
use bulkhead::threadpool::ThreadPoolBulkhead;
use serde_json::{json, Value};
use std::collections::BTreeMap;
use std::sync::{Arc, Condvar, Mutex};

/// Every golden file: (name without .json, content).
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("semaphore", semaphore()),
        ("thread_pool", thread_pool()),
        ("sizing", sizing()),
        ("adaptive", adaptive()),
        ("tenants", tenants()),
        ("shuffle", shuffle()),
        ("consistency", consistency()),
        ("loadtest", loadtest()),
    ]
}

fn admit_str<T>(a: &Admit<T>) -> String {
    match a {
        Admit::Run(_) => "run".into(),
        Admit::Queued => "queued".into(),
        Admit::Rejected(_, r) => format!("rejected ({})", r.as_str()),
    }
}

/// Example 1: one worker calls three dependencies; C hangs. With one shared
/// pool, C's calls take every slot and a call to A is refused. With a
/// bulkhead per dependency, C fills only its own pool (4 running, 2 queued,
/// the rest rejected at once) and A is untouched.
pub fn semaphore() -> Value {
    // One shared pool of 12 slots and a queue of 6.
    let mut shared: Bulkhead<String> = Bulkhead::new("shared", Box::new(FixedLimit(12)), 6);
    let mut shared_trace = Vec::new();
    for i in 1..=18 {
        let a = shared.try_acquire(format!("c{i}"));
        shared_trace.push(json!({"call": format!("c{i}"), "result": admit_str(&a)}));
    }
    let a1 = shared.try_acquire("a1".to_string());
    shared_trace.push(json!({"call": "a1", "result": admit_str(&a1)}));

    // One pool per dependency: A 4, B 4, C 4, each with a queue of 2.
    let mut pools: BTreeMap<&str, Bulkhead<String>> = ["a", "b", "c"]
        .into_iter()
        .map(|n| (n, Bulkhead::new(n, Box::new(FixedLimit(4)), 2)))
        .collect();
    let mut trace = Vec::new();
    let mut step =
        |pools: &mut BTreeMap<&str, Bulkhead<String>>, op: &str, pool: &str, call: &str| {
            let p = pools.get_mut(pool).unwrap();
            let result = match op {
                "acquire" => admit_str(&p.try_acquire(call.to_string())),
                "release" => {
                    let run = p.release(None);
                    format!("released; now running {:?}", run)
                }
                _ => {
                    // c2 finishes, but the caller of the oldest queued call
                    // (`call`) already gave up: its permit goes to nobody.
                    let (run, dead) = p.release_where(None, |c| c != call);
                    format!("c2 finished; dropped {dead:?} (deadline passed), now running {run:?}")
                }
            };
            trace.push(
                json!({"op": op, "pool": pool, "call": call, "result": result,
                          "in_flight": p.in_flight(), "queued": p.queued()}),
            );
        };
    for i in 1..=8 {
        step(&mut pools, "acquire", "c", &format!("c{i}"));
    }
    for i in 1..=3 {
        step(&mut pools, "acquire", "a", &format!("a{i}"));
    }
    step(&mut pools, "release", "c", "c1");
    step(&mut pools, "expire", "c", "c6");
    step(&mut pools, "acquire", "c", "c9");
    let stats: BTreeMap<&str, Value> = pools
        .iter()
        .map(|(n, p)| {
            let s = p.stats();
            (
                *n,
                json!({"admitted": s.admitted, "queued": s.queued, "rejected_full": s.rejected_full,
                       "expired": s.expired, "peak_in_flight": s.peak_in_flight, "peak_queue": s.peak_queue}),
            )
        })
        .collect();
    json!({
        "shared_pool": {"limit": 12, "queue": 6, "trace": shared_trace,
                        "a_call_result": admit_str(&a1)},
        "per_dependency": {"limit": 4, "queue": 2, "trace": trace, "stats": stats},
    })
}

/// Example 2: a thread-pool bulkhead. Payments has 2 threads and a queue of
/// 3; while its calls hang, 8 submissions give 5 accepted and 3 rejected,
/// and the catalog pool still answers at once.
pub fn thread_pool() -> Value {
    let payments = ThreadPoolBulkhead::new("payments", 2, 3);
    let catalog = ThreadPoolBulkhead::new("catalog", 2, 0);
    let gate = Arc::new((Mutex::new(false), Condvar::new()));
    let mut accepted = Vec::new();
    let mut results = Vec::new();
    for i in 0..8u32 {
        let g = gate.clone();
        let r = payments.submit(move || {
            let (m, cv) = &*g;
            let mut open = m.lock().unwrap();
            while !*open {
                open = cv.wait(open).unwrap();
            }
            i
        });
        results.push(if r.is_ok() { "accepted" } else { "rejected" });
        if let Ok(rx) = r {
            accepted.push(rx);
        }
    }
    // Wait (by polling state, never by timing) until both threads are busy.
    while payments.stats().active < 2 {
        std::thread::sleep(std::time::Duration::from_millis(1));
    }
    let during = payments.stats();
    let catalog_answer = catalog.submit(|| "sku-1 in stock").unwrap().recv().unwrap();
    {
        let (m, cv) = &*gate;
        *m.lock().unwrap() = true;
        cv.notify_all();
    }
    let done: Vec<u32> = accepted.into_iter().map(|r| r.recv().unwrap()).collect();
    while payments.stats().completed < 5 {
        std::thread::sleep(std::time::Duration::from_millis(1));
    }
    let after = payments.stats();
    json!({
        "payments": {"threads": 2, "queue": 3, "submissions": results,
                     "while_hung": {"active": during.active, "queued": during.queued, "rejected": during.rejected},
                     "completed_jobs": done,
                     "after": {"active": after.active, "queued": after.queued, "completed": after.completed, "rejected": after.rejected}},
        "catalog_while_payments_hung": catalog_answer,
    })
}

/// Example 3: sizing. Little's law gives the average concurrency; Erlang B
/// says how many slots keep rejections below a target; a simulation of one
/// pool checks both.
pub fn sizing() -> Value {
    let w = standard_workload();
    let per_worker = w.tenant_rate * (w.tenants - 1) as f64 / w.workers as f64;
    let deps: Vec<Value> = (0..3)
        .map(|d| {
            let rate = per_worker * w.mix[d];
            let normal = littles_law(rate, w.deps[d].mean_ms);
            let peak = littles_law(rate * PLANNED_PEAK, w.deps[d].mean_ms);
            json!({"dep": w.deps[d].name, "rate_per_s": round_to(rate, 2), "mean_ms": w.deps[d].mean_ms,
                   "erlangs_normal": round_to(normal, 3), "erlangs_planned_peak": round_to(peak, 3),
                   "slots_for_1pct": size_for_blocking(peak, 0.01),
                   "slots_for_0_1pct": size_for_blocking(peak, 0.001),
                   "slots_for_0_01pct": size_for_blocking(peak, 0.0001)})
        })
        .collect();
    let fixed = fixed_limits(&w, PLANNED_PEAK, PLANNED_BLOCKING);
    // 10 erlangs (500 calls/s x 20 ms) into pools of several sizes.
    let check: Vec<Value> = [10usize, 12, 15, 18, 21]
        .iter()
        .map(|&c| {
            let r = simulate_pool(500.0, 20.0, c, 100_000, 3);
            json!({"slots": c, "erlang_b_pct": round_to(100.0 * erlang_b(10.0, c), 3),
                   "simulated_pct": round_to(100.0 * r.blocking, 3),
                   "mean_in_flight": round_to(r.mean_in_flight, 2),
                   "littles_law": round_to(r.littles_law, 2), "offered": r.offered})
        })
        .collect();
    json!({
        "per_worker_rate_per_s": round_to(per_worker, 2),
        "planned_peak_factor": PLANNED_PEAK,
        "planned_blocking": PLANNED_BLOCKING,
        "deps": deps,
        "fixed_limits": {"A": fixed[0], "B": fixed[1], "C": fixed[2]},
        "threads_per_worker": w.threads,
        "erlang_b_check_10_erlangs": check,
        "pooling_0_1pct": {"one_pool_40_erlangs": size_for_blocking(40.0, 0.001),
                           "four_pools_10_erlangs_each": 4 * size_for_blocking(10.0, 0.001)},
    })
}

fn phase_json(r: &bulkhead::sim::PhaseResult) -> Value {
    json!({"phase": r.phase, "offered": r.offered, "ok": r.ok, "rejected": r.rejected,
           "timeouts": r.timeouts, "ok_pct": round_to(100.0 * r.ok as f64 / r.offered.max(1) as f64, 1),
           "p50_us": r.p50_us, "p99_us": r.p99_us, "mean_limit": r.mean_limit})
}

/// Example 4: fixed vs AIMD vs gradient in front of one dependency through
/// normal load, an overload, the loss of half its servers and recovery.
pub fn adaptive() -> Value {
    let phases = limiter_phases();
    let mut rows = Vec::new();
    let mut all = limiters();
    let mut library = GradientLimit::new(20, 1, 200, 200_000);
    library.congested_slowdown = 1.0;
    all.push(("gradient, long average at full speed", Box::new(library)));
    for (name, limit) in all {
        let (res, timeline) = simulate_limiter(limit, &phases, 200, 11);
        rows.push(
            json!({"limiter": name, "phases": res.iter().map(phase_json).collect::<Vec<_>>(),
                         "limit_every_100ms": timeline}),
        );
    }
    json!({
        "dependency": {"servers": 20, "mean_ms": 10.0, "capacity_per_s": 2000, "timeout_ms": 200},
        "phases": phases.iter().map(|p| json!({"name": p.name, "ms": p.ms, "rate_per_s": p.rate_per_s,
                                               "servers": p.servers})).collect::<Vec<_>>(),
        "limiters": rows,
    })
}

fn brief(r: &SimReport) -> Value {
    json!({"name": r.name, "healthy_success_pct": r.healthy_success_pct, "p99_us": r.p99_us,
           "tenants_affected": r.tenants_affected, "noisy_success_pct": r.noisy_success_pct,
           "rejected_by_reason": {"full": r.rejected_attempts[0], "tenant_cap": r.rejected_attempts[1],
                                  "threads": r.rejected_attempts[3]}})
}

/// Example 5: per-tenant caps. One pool of 16 with a 25% cap: the noisy
/// tenant gets 4 permits, everybody else still gets in. Then the load-test
/// workload with and without the cap.
pub fn tenants() -> Value {
    let mut pool: Bulkhead<String> = Bulkhead::new("a", Box::new(FixedLimit(16)), 0);
    let mut cap: TenantLimiter<String> = TenantLimiter::new(0.25);
    let mut trace = Vec::new();
    let mut try_call = |tenant: &str, trace: &mut Vec<Value>| {
        let t = tenant.to_string();
        let result = if !cap.try_enter(&t, pool.limit()) {
            "rejected (tenant_cap)".to_string()
        } else {
            let a = pool.try_acquire(t.clone());
            if !matches!(a, Admit::Run(_)) {
                cap.leave(&t);
            }
            admit_str(&a)
        };
        trace.push(
            json!({"tenant": tenant, "result": result, "pool_in_flight": pool.in_flight(),
                          "tenant_holds": cap.held(&t)}),
        );
    };
    for _ in 0..6 {
        try_call("noisy", &mut trace);
    }
    for t in ["t1", "t2", "t3"] {
        try_call(t, &mut trace);
    }
    let w = standard_workload();
    let cfgs = standard_configs(&w);
    let mut capped = cfgs[2].clone();
    capped.name = "adaptive + tenant cap 25%".into();
    capped.tenant_share = Some(0.25);
    let mut both = cfgs[3].clone();
    both.name = "adaptive + shuffle shards + tenant cap 25%".into();
    both.tenant_share = Some(0.25);
    let runs: Vec<Value> = [&cfgs[2], &capped, &cfgs[3], &both]
        .iter()
        .map(|c| brief(&simulate(&w, c)))
        .collect();
    json!({
        "one_pool": {"limit": 16, "share": 0.25, "cap": cap.cap(16), "trace": trace},
        "load_test_workload": runs,
    })
}

/// Example 6: cells and shuffle sharding. The overlap math, a poisoned
/// tenant on 8 workers, and a tenant directory that rebalances and
/// quarantines.
pub fn shuffle() -> Value {
    let math: Vec<Value> = [(8u64, 2u64), (8, 4), (16, 4), (100, 5), (2048, 4)]
        .iter()
        .map(|&(n, k)| {
            let dist = overlap_distribution(n, k);
            json!({"workers": n, "shard": k, "combinations": binomial(n, k).to_string(),
                   "p_full_overlap": format!("{:.3e}", full_overlap(n, k)),
                   "p_any_overlap_pct": round_to(100.0 * any_overlap(n, k), 2),
                   "p_exactly": dist.iter().map(|(a, b)| round_to(*a as f64 / *b as f64, 6)).collect::<Vec<_>>(),
                   "expected_full_overlaps_of_99": round_to(99.0 * full_overlap(n, k), 3)})
        })
        .collect();
    let tenants: Vec<String> = (0..100).map(|t| format!("tenant-{t}")).collect();
    let culprit = "tenant-0";
    // No isolation: every tenant on every worker; the poison request is
    // retried until it has crashed every worker.
    let everyone: BTreeMap<String, Vec<usize>> = tenants
        .iter()
        .map(|t| (t.clone(), (0..8).collect()))
        .collect();
    let none = blast_radius(&everyone, &(0..8).collect::<Vec<_>>(), culprit);
    // Cells: 4 cells of 2 workers.
    let mut cells = CellRouter::new(4, 2);
    for t in &tenants {
        cells.place(t);
    }
    let cell_assign = cells.assignment();
    let cell_blast = blast_radius(&cell_assign, &cell_assign[culprit], culprit);
    // Shuffle shards of 2 out of the same 8 workers.
    let sharder = ShuffleSharder::new(8, 2, 7);
    let shard_assign: BTreeMap<String, Vec<usize>> = tenants
        .iter()
        .map(|t| (t.clone(), sharder.shard(t)))
        .collect();
    let shard_blast = blast_radius(&shard_assign, &shard_assign[culprit], culprit);
    let blast = |name: &str, b: &bulkhead::shard::Blast, failed: Vec<usize>| {
        json!({"layout": name, "failed_workers": failed, "all_workers_lost": b.all_lost,
               "some_workers_lost": b.some_lost, "untouched": b.untouched,
               "all_lost_pct": round_to(100.0 * b.all_lost as f64 / 99.0, 1)})
    };
    // A bigger fleet: 100 workers, shards of 5, 10,000 tenants.
    let big = ShuffleSharder::new(100, 5, 7);
    let big_culprit = big.shard("tenant-0");
    let big_full = (1..10_000)
        .filter(|t| big.shard(&format!("tenant-{t}")) == big_culprit)
        .count();
    let big_any = (1..10_000)
        .filter(|t| {
            big.shard(&format!("tenant-{t}"))
                .iter()
                .any(|w| big_culprit.contains(w))
        })
        .count();
    // The directory: rebalance after adding a cell, quarantine the culprit.
    let before = cells.load();
    let added = cells.add_cell(2, false);
    let after_add = cells.load();
    let moves = cells.rebalance();
    let after_rebalance = cells.load();
    let q = cells.quarantine(culprit, 2).unwrap();
    json!({
        "overlap_math": math,
        "poison_tenant_on_8_workers": {
            "tenants": 100, "culprit": culprit,
            "culprit_shard": shard_assign[culprit], "culprit_cell_workers": cell_assign[culprit],
            "layouts": [blast("no isolation", &none, (0..8).collect()),
                        blast("4 cells of 2 workers", &cell_blast, cell_assign[culprit].clone()),
                        blast("shuffle shards of 2 of 8", &shard_blast, shard_assign[culprit].clone())],
            "expected_all_lost": {"cells": round_to(99.0 / 4.0, 2), "shuffle": round_to(99.0 / 28.0, 2)},
        },
        "big_fleet": {"workers": 100, "shard": 5, "tenants": 10_000, "full_overlaps_with_tenant_0": big_full,
                      "any_overlap_with_tenant_0": big_any,
                      "expected_any": round_to(9_999.0 * any_overlap(100, 5), 1)},
        "directory": {
            "load_before": before, "added_cell": added, "load_after_add": after_add,
            "moves_to_rebalance": moves.len(), "load_after_rebalance": after_rebalance,
            "hash_mod_moves_4_to_5": hash_mod_moves(&tenants, 4, 5),
            "quarantine": {"tenant": q.tenant, "from_cell": q.from, "to_cell": q.to,
                           "workers": cells.cells()[q.to].workers.clone()},
            "version": cells.version(),
        },
    })
}

/// Example 7: one limit shared by several gateway instances. Exact with
/// compare-and-set, broken by a read-then-write, and only eventually right
/// with local limits after a scale-out.
pub fn consistency() -> Value {
    let store = VersionedStore::new();
    let mut a = GlobalSemaphore::new(&store, 40);
    let mut b = GlobalSemaphore::new(&store, 40);
    let mut granted = 0;
    for i in 0..50 {
        let ok = if i % 2 == 0 {
            a.try_acquire()
        } else {
            b.try_acquire()
        };
        granted += ok as u32;
    }
    let cas = json!({"limit": 40, "attempts": 50, "granted": granted, "store_value": store.read().0,
                     "round_trips": a.round_trips + b.round_trips});
    let naive_store = VersionedStore::new();
    naive_store.write(39);
    let (x, y) = (
        NaiveGlobalSemaphore::new(&naive_store, 40),
        NaiveGlobalSemaphore::new(&naive_store, 40),
    );
    let (dx, dy) = (x.decide(), y.decide());
    x.commit(dx.unwrap());
    y.commit(dy.unwrap());
    let naive = json!({"limit": 40, "in_flight_before": 39, "both_saw_room": dx.is_some() && dy.is_some(),
                       "calls_running": 41, "store_says": naive_store.read().0});
    let stale = json!({"global_limit": 40, "per_instance_for_4": local_limit(40, 4),
                       "after_scale_out_to_8_with_stale_count": stale_local_overshoot(40, 4, 8),
                       "after_config_reaches_all_8": stale_local_overshoot(40, 8, 8)});
    json!({"compare_and_set": cas, "read_then_write": naive, "local_limits": stale})
}

fn report_json(r: &SimReport) -> Value {
    json!({"name": r.name, "requests": r.requests, "healthy_requests": r.healthy_requests,
           "healthy_ok": r.healthy_ok, "healthy_success_pct": r.healthy_success_pct,
           "p50_us": r.p50_us, "p95_us": r.p95_us, "p99_us": r.p99_us,
           "rejected": r.rejected,
           "rejected_attempts": {"full": r.rejected_attempts[0], "tenant_cap": r.rejected_attempts[1],
                                 "queue_timeout": r.rejected_attempts[2], "threads": r.rejected_attempts[3]},
           "timeouts": r.timeouts, "retries": r.retries, "tenants_affected": r.tenants_affected,
           "noisy_success_pct": r.noisy_success_pct, "slow_dep_success_pct": r.slow_dep_success_pct,
           "healthy_success_by_second": r.timeline,
           "slow_dep_success_by_second": r.slow_dep_timeline,
           "worker0_limits_every_500ms": r.limits_w0})
}

/// The `make load-test` simulation.
pub fn loadtest() -> Value {
    let (w, reports) = run_standard();
    let fixed = fixed_limits(&w, PLANNED_PEAK, PLANNED_BLOCKING);
    json!({
        "workload": {"duration_ms": w.duration_ms, "tenants": w.tenants, "tenant_rate": w.tenant_rate,
                     "noisy_tenant": w.noisy_tenant, "noisy_rate": w.noisy_rate,
                     "noisy_window_ms": [w.noisy_from_ms, w.noisy_to_ms],
                     "mix": w.mix, "deps": w.deps.iter().map(|d| json!({"name": d.name, "servers": d.servers,
                                                                        "mean_ms": d.mean_ms})).collect::<Vec<_>>(),
                     "slow_dep": w.deps[w.slow_dep].name, "slow_mean_ms": w.slow_mean_ms,
                     "slow_window_ms": [w.slow_from_ms, w.slow_to_ms], "timeout_ms": w.timeout_ms,
                     "workers": w.workers, "threads_per_worker": w.threads,
                     "fixed_limits": fixed, "shard_size": 2},
        "configs": reports.iter().map(report_json).collect::<Vec<_>>(),
    })
}
