//! Failure injection on the virtual clock: one slow dependency of three and
//! one noisy tenant of 100, run through the real bulkhead, limit and shard
//! code. Each test is one row of the README failure table.
//!
//! Author: Animesh Kumar Dubey

use bulkhead::global::{GlobalSemaphore, NaiveGlobalSemaphore, VersionedStore};
use bulkhead::shard::{blast_radius, CellRouter, ShuffleSharder};
use bulkhead::sim::{run_standard, simulate, standard_configs, standard_workload, SimReport};
use std::collections::BTreeMap;
use std::sync::{Arc, Barrier, OnceLock};
use std::thread;

fn standard() -> &'static Vec<SimReport> {
    static RUN: OnceLock<Vec<SimReport>> = OnceLock::new();
    RUN.get_or_init(|| run_standard().1)
}

fn report(name: &str) -> &'static SimReport {
    standard()
        .iter()
        .find(|r| r.name == name)
        .unwrap_or_else(|| panic!("no config {name}"))
}

#[test]
fn without_a_bulkhead_the_slow_dependency_takes_the_healthy_path_down() {
    let none = report("no bulkhead");
    assert!(none.healthy_success_pct < 60.0, "{none:?}");
    assert!(none.p99_us > 900_000, "healthy calls wait behind C");
    assert_eq!(none.tenants_affected, 99);
    assert_eq!(none.rejected, 0, "nothing is ever refused, it just queues");
}

#[test]
fn a_fixed_pool_per_dependency_keeps_the_healthy_path_up() {
    let none = report("no bulkhead");
    let fixed = report("fixed per dependency");
    assert!(fixed.healthy_success_pct > 90.0, "{fixed:?}");
    assert!(fixed.p99_us < none.p99_us / 5);
    assert!(fixed.rejected > 0, "isolation works by refusing calls to C");
    assert!(fixed.timeouts < none.timeouts / 10);
}

#[test]
fn the_adaptive_limit_shrinks_c_and_leaves_it_able_to_recover() {
    let fixed = report("fixed per dependency");
    let adaptive = report("adaptive (gradient)");
    assert!(adaptive.healthy_success_pct > 90.0);
    assert!(
        adaptive.timeouts < fixed.timeouts,
        "fewer calls wait out the timeout"
    );
    assert!(adaptive.slow_dep_success_pct > fixed.slow_dep_success_pct);
    // C turns slow at 5 s; the first timeouts land a second later (the
    // timeout is 1 s), and from 7 s to 14 s the limit on C stays far below
    // its starting value of 7.
    let c_limits_in_window: Vec<usize> = adaptive.limits_w0[14..28].iter().map(|l| l[2]).collect();
    assert!(
        c_limits_in_window.iter().all(|&l| l <= 6),
        "{c_limits_in_window:?}"
    );
}

/// Why C's success differs over the whole run although no call to C
/// succeeds while C is slow: a call that was abandoned at its deadline still
/// occupies C. Fixed pools keep sending seven calls per worker and leave a
/// backlog that outlasts the run; the shrunken limit leaves almost none.
#[test]
fn nothing_gets_through_slow_c_but_a_small_backlog_lets_it_recover() {
    for r in standard() {
        let t = &r.slow_dep_timeline;
        assert!(t[..4].iter().all(|&p| p == 100.0), "{}: {t:?}", r.name);
        assert!(t[5..15].iter().all(|&p| p == 0.0), "{}: {t:?}", r.name);
        let after = &t[16..];
        if r.name.starts_with("adaptive") {
            assert!(after.iter().all(|&p| p > 90.0), "{}: {t:?}", r.name);
        } else {
            assert!(after.iter().all(|&p| p == 0.0), "{}: {t:?}", r.name);
        }
    }
}

/// Shuffle sharding: only tenants whose whole shard is the noisy tenant's
/// shard are affected, and the simulation agrees with the blast-radius count.
#[test]
fn shuffle_shards_confine_the_noisy_tenant() {
    let shuffled = report("adaptive + shuffle shards");
    let sharder = ShuffleSharder::new(8, 2, 7);
    let assignment: BTreeMap<String, Vec<usize>> = (0..100)
        .map(|t| format!("tenant-{t}"))
        .map(|t| (t.clone(), sharder.shard(&t)))
        .collect();
    let blast = blast_radius(&assignment, &assignment["tenant-0"], "tenant-0");
    assert_eq!(shuffled.tenants_affected, blast.all_lost);
    assert!(shuffled.tenants_affected <= 5, "{shuffled:?}");
    assert!(shuffled.healthy_success_pct > 98.0);
    for other in ["no bulkhead", "fixed per dependency", "adaptive (gradient)"] {
        assert_eq!(report(other).tenants_affected, 99, "{other}");
    }
}

#[test]
fn a_per_tenant_cap_protects_everyone_else() {
    let w = standard_workload();
    let mut cfg = standard_configs(&w).remove(2);
    cfg.tenant_share = Some(0.25);
    let capped = simulate(&w, &cfg);
    assert_eq!(capped.tenants_affected, 0, "{capped:?}");
    assert!(capped.healthy_success_pct > 99.9);
    assert!(
        capped.noisy_success_pct < 60.0,
        "the noisy tenant pays for its own load"
    );
}

/// The simulated client retries a refused call once. Checked on the totals,
/// also in a run that refuses two calls of three: a second retry of each
/// would push the total over the number of requests.
#[test]
fn retries_are_bounded() {
    let w = standard_workload();
    let mut harsh = standard_configs(&w).remove(3);
    harsh.tenant_share = Some(0.25);
    let harsh = simulate(&w, &harsh);
    assert!(harsh.rejected * 3 > harsh.requests * 2 - harsh.requests / 10);
    for r in standard().iter().chain([&harsh]) {
        assert!(
            r.retries <= r.requests,
            "{}: at most one retry per request",
            r.name
        );
    }
}

#[test]
fn simulation_is_deterministic() {
    let w = standard_workload();
    let cfg = standard_configs(&w).remove(1);
    assert_eq!(simulate(&w, &cfg), simulate(&w, &cfg));
}

/// A poisoned tenant crashes the workers it is routed to. Cells and shuffle
/// shards bound how many other tenants lose everything.
#[test]
fn a_poisoned_tenant_takes_down_only_its_cell_or_shard() {
    let tenants: Vec<String> = (0..100).map(|t| format!("tenant-{t}")).collect();
    let mut cells = CellRouter::new(4, 2);
    for t in &tenants {
        cells.place(t);
    }
    let a = cells.assignment();
    let cell_blast = blast_radius(&a, &a["tenant-0"], "tenant-0");
    assert_eq!(cell_blast.all_lost + cell_blast.some_lost, 24);
    // Quarantine moves the culprit to its own cell: nobody else shares it.
    let mv = cells.quarantine("tenant-0", 2).unwrap();
    let a = cells.assignment();
    let after = blast_radius(&a, &a["tenant-0"], "tenant-0");
    assert_eq!((after.all_lost, after.some_lost), (0, 0), "{mv:?}");
}

/// Strong (CAS) global limit under real threads: never over the limit.
#[test]
fn global_cas_semaphore_never_overshoots_under_threads() {
    let store = Arc::new(VersionedStore::new());
    let limit = 25;
    let barrier = Arc::new(Barrier::new(8));
    let granted: usize = (0..8)
        .map(|_| {
            let (store, barrier) = (store.clone(), barrier.clone());
            thread::spawn(move || {
                let mut sem = GlobalSemaphore::new(&store, limit);
                barrier.wait();
                (0..10).filter(|_| sem.try_acquire()).count()
            })
        })
        .collect::<Vec<_>>()
        .into_iter()
        .map(|h| h.join().unwrap())
        .sum();
    assert_eq!(granted, limit as usize);
    assert_eq!(store.read().0, limit);
}

/// The anomaly the CAS prevents: two instances read 39, both write 40, and
/// 41 calls run while the store says 40.
#[test]
fn naive_read_then_write_loses_an_update() {
    let store = VersionedStore::new();
    store.write(39);
    let (a, b) = (
        NaiveGlobalSemaphore::new(&store, 40),
        NaiveGlobalSemaphore::new(&store, 40),
    );
    let (va, vb) = (a.decide(), b.decide());
    assert_eq!((va, vb), (Some(40), Some(40)), "both see room");
    a.commit(va.unwrap());
    b.commit(vb.unwrap());
    assert_eq!(store.read().0, 40, "40 recorded, 41 running");
}
