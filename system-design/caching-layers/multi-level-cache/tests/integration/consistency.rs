//! Near-cache consistency with real threads, the stale-read window on the
//! simulation, and the L2 node failure runs.
//!
//! Author: Animesh Kumar Dubey

use multi_level_cache::fleet::{Fleet, FleetConfig};
use multi_level_cache::l1::L1Config;
use multi_level_cache::sim::{
    failure_configs, generate, run_failure, simulate, standard_configs, Latency, Workload,
};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::thread;

fn small_workload() -> Workload {
    Workload {
        instances: 10,
        rate_per_instance: 500.0,
        duration_ms: 6_000,
        catalog: 5_000,
        write_share: 0.01,
        write_keys: 200,
        ..multi_level_cache::sim::standard_workload()
    }
}

/// Four writers and eight readers on 4 instances, same 16 keys, real
/// threads, once with an L1 that holds every key and once with one that
/// evicts all the time. With versioned entries no reader ever sees a version
/// older than one it already saw on the same instance, and after the last
/// write every instance reads the last version.
#[test]
fn versioned_entries_never_go_back_in_time_under_concurrency() {
    for l1_capacity in [1_000, 8] {
        write_and_read_with_threads(l1_capacity);
    }
}

/// 16 keys: as many as the smallest floor table holds.
const KEYS: u64 = 16;

fn write_and_read_with_threads(l1_capacity: usize) {
    let f: Arc<Fleet<String>> = Arc::new(Fleet::new(
        FleetConfig {
            catalog: KEYS,
            l1: Some(L1Config {
                capacity: l1_capacity,
                ..L1Config::default()
            }),
            ..FleetConfig::default()
        },
        |id| format!("{id}"),
    ));
    let stop = Arc::new(AtomicBool::new(false));
    let writers: Vec<_> = (0..4)
        .map(|w| {
            let f = f.clone();
            thread::spawn(move || {
                for n in 0..300u64 {
                    f.write(w, 1 + (n * 7 + w as u64) % KEYS, format!("w{w}-{n}"), 0);
                }
            })
        })
        .collect();
    let readers: Vec<_> = (0..8)
        .map(|r| {
            let (f, stop) = (f.clone(), stop.clone());
            thread::spawn(move || {
                let inst = r % 4;
                let mut seen = [0u64; KEYS as usize + 1];
                let mut reads = 0;
                while !stop.load(Ordering::Relaxed) || reads < 1_000 {
                    let key = 1 + (reads * 3 + r as u64) % KEYS;
                    let got = f.read(inst, key, 0).version;
                    assert!(
                        got >= seen[key as usize],
                        "instance {inst} key {key}: read version {got} after {}",
                        seen[key as usize]
                    );
                    seen[key as usize] = got;
                    reads += 1;
                    // Readers that spin on the locks can keep the writers out
                    // of them for minutes on a busy machine.
                    if reads % 64 == 0 {
                        thread::yield_now();
                    }
                }
            })
        })
        .collect();
    for w in writers {
        w.join().unwrap();
    }
    stop.store(true, Ordering::Relaxed);
    for r in readers {
        r.join().unwrap();
    }
    for key in 1..=KEYS {
        let latest = f.db().version(key);
        for i in 0..4 {
            assert_eq!(f.read(i, key, 0).version, latest, "instance {i} key {key}");
        }
    }
}

/// The same race without versioning: a fill that read the database before
/// a write lands after the invalidation and an old value sits in L1 until
/// its TTL. Staged deterministically with the fleet's own operations.
#[test]
fn without_versions_a_late_fill_overwrites_a_newer_value() {
    for versioned in [true, false] {
        let f: Fleet<String> = Fleet::new(
            FleetConfig {
                l1: Some(L1Config {
                    versioned,
                    ..L1Config::default()
                }),
                ..FleetConfig::default()
            },
            |id| format!("{id}"),
        );
        f.read(1, 5, 0);
        let (v2, _) = f.write(0, 5, "new".into(), 1_000);
        // Instance 1's slow fetch of version 1 (started before the write)
        // finishes now.
        f.l1_put(1, 5, 1, Some("5".into()), 2_000);
        let got = f.read(1, 5, 3_000).version;
        if versioned {
            assert_eq!(got, v2, "the floor refuses the old fill");
        } else {
            assert_eq!(got, 1, "without versions the old value wins");
        }
    }
}

/// The stale-read window measured on the simulation: with invalidation it
/// is a few milliseconds except for lost messages, which the L1 TTL
/// bounds; with TTL only it is the TTL.
#[test]
fn stale_window_with_and_without_invalidation() {
    let w = Workload {
        // Lose 2% of the messages so the TTL bound is exercised.
        ..small_workload()
    };
    let ops = generate(&w);
    let mut lat = Latency::default();
    lat.bus.loss = 0.02;
    let cfgs = standard_configs();
    let with = simulate(&w, &ops, &cfgs[2], &lat);
    let ttl_only = simulate(&w, &ops, &cfgs[3], &lat);
    let bound_ms = 11_000;
    assert!(with.invalidations_lost > 0);
    assert!(with.stale_max_ms <= bound_ms, "{}", with.stale_max_ms);
    assert!(
        ttl_only.stale_max_ms <= bound_ms,
        "{}",
        ttl_only.stale_max_ms
    );
    assert!(
        ttl_only.stale_reads > 20 * with.stale_reads.max(1),
        "invalidation cuts stale reads: {} vs {}",
        ttl_only.stale_reads,
        with.stale_reads
    );
    // L2 only (no near cache) has no L1 staleness at all.
    let l2_only = simulate(&w, &ops, &cfgs[0], &lat);
    assert!(l2_only.stale_reads * 1_000 < l2_only.reads);
}

/// The L2 node failure: coalescing cuts the database spike, L1 cuts it
/// more, a second copy removes it; the dead node's timeouts stop once it
/// is detected.
#[test]
fn l2_node_failure_runs() {
    let (_, r) = run_failure();
    let fail_s = (failure_configs()[0].failure.unwrap().at_ms / 1000) as usize;
    let spike: Vec<u64> = r.iter().map(|x| x.db_reads_per_s[fail_s]).collect();
    let before: Vec<u64> = r.iter().map(|x| x.db_reads_per_s[fail_s - 1]).collect();
    assert!(spike[0] > spike[1], "coalescing helps: {spike:?}");
    assert!(spike[1] > spike[2], "L1 absorbs reads: {spike:?}");
    assert!(
        spike[3] <= before[3],
        "a second copy: no spike: {spike:?} {before:?}"
    );
    assert!(
        spike[0] as f64 > 2.5 * before[0] as f64,
        "{spike:?} {before:?}"
    );
    for x in &r {
        assert!(
            x.l2_timeouts > 0,
            "{}: requests to the dead node before detection",
            x.name
        );
        assert_eq!(x.reads, r[0].reads);
    }
    assert!(
        r[0].p99_us_per_s[fail_s] > 100_000,
        "no coalescing: the failure second's p99 is huge"
    );
}
