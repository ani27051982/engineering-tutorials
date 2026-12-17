//! The deterministic scripts behind the regression golden files (the
//! lesson's worked examples).
//!
//! `cmd/golden` (`make golden`) writes their output to
//! `tests/regression/golden/`, `cmd/scenarios` prints it, and the regression
//! suite runs them again and compares. All three include this one file
//! (`#[path = ...] mod scenarios;`), so they can never drift apart.
//!
//! Author: Animesh Kumar Dubey

use multi_level_cache::bus::{Bus, BusConfig, Invalidation};
use multi_level_cache::fleet::{Fleet, FleetConfig};
use multi_level_cache::l1::{L1Config, NearCache, Policy, PutOutcome};
use multi_level_cache::l2::{L2Cluster, L2Config, Ring};
use multi_level_cache::mattson::{
    l1_miss_stream, lru_hits, size_levels, stack_distances, stack_distances_after,
};
use multi_level_cache::rng::round_to;
use multi_level_cache::sim::{
    generate, read_trace, run_failure, run_standard, standard_workload, Latency, SimReport,
    Workload,
};
use serde_json::{json, Value};

/// Every golden file: (name without .json, content).
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("read_path", read_path()),
        ("invalidation", invalidation()),
        ("admission", admission()),
        ("sizing", sizing()),
        ("expiry", expiry()),
        ("l2_failure", l2_failure()),
        ("loadtest", loadtest()),
    ]
}

const MS: u64 = 1_000;
const S: u64 = 1_000_000;

fn pct(a: u64, b: u64) -> f64 {
    round_to(100.0 * a as f64 / b.max(1) as f64, 2)
}

/// The latency model of the simulation, as one number per level, for the
/// "modelled latency" column of the read-path trace.
fn modelled_us(source: &str, l2_round_trips: u32, l1: bool) -> u64 {
    let lat = Latency::default();
    let l2 = (lat.l2_rtt_base_us as f64 + lat.l2_rtt_mean_extra_us) as u64;
    let db = (lat.db_base_us as f64 + lat.db_mean_extra_us) as u64;
    let l1_cost = if l1 { lat.l1_us } else { 0 };
    match source {
        "l1" => lat.l1_us,
        "l2" => l1_cost + l2_round_trips as u64 * l2,
        _ => l1_cost + l2_round_trips as u64 * l2 + db,
    }
}

/// Example 1: one item and one missing id through the three levels on a
/// fleet of 3 instances (L1 W-TinyLFU, L2 of 3 nodes with 2 copies).
pub fn read_path() -> Value {
    let f: Fleet<String> = Fleet::new(
        FleetConfig {
            instances: 3,
            catalog: 100,
            ..FleetConfig::default()
        },
        |id| format!("item-{id} v1"),
    );
    let mut steps = Vec::new();
    let mut t = 0;
    let mut read = |f: &Fleet<String>, inst: usize, key: u64, t: u64| {
        let r = f.read(inst, key, t);
        // L2 round trips on the read path: gets only (fills are async).
        // L2 round trips on the read path: an L2 miss asks every owner (2 copies)
        // before the database; fills are not on the read's critical path here.
        let rt = match r.source.as_str() {
            "l1" => 0,
            "l2" => 1,
            _ => f.l2().config().replicas as u32,
        };
        steps.push(json!({
            "t_ms": t / MS, "instance": inst, "op": "GET", "key": key,
            "source": r.source.as_str(), "version": r.version,
            "value": r.value.clone().unwrap_or_else(|| "(not found)".into()),
            "l2_requests": r.l2_requests,
            "modelled_latency_us": modelled_us(r.source.as_str(), rt, true),
            "db_reads_so_far": f.db().reads(),
        }));
    };
    read(&f, 0, 42, t);
    t += MS;
    read(&f, 0, 42, t);
    t += MS;
    read(&f, 1, 42, t);
    t += MS;
    read(&f, 0, 500, t);
    t += MS;
    read(&f, 0, 500, t);
    t += MS;
    read(&f, 2, 500, t);
    t += MS;
    let (v, lost) = f.write(0, 42, "item-42 v2".into(), t);
    let write_42 = json!({"t_ms": t / MS, "instance": 0, "op": "PUT", "key": 42, "version": v,
                          "invalidations_lost": lost});
    t += MS;
    read(&f, 1, 42, t);
    t += MS;
    read(&f, 0, 42, t);
    t += MS;
    let (v, _) = f.write(2, 500, "item-500 created".into(), t);
    let write_500 = json!({"t_ms": t / MS, "instance": 2, "op": "PUT", "key": 500, "version": v});
    t += MS;
    read(&f, 0, 500, t);
    let owners = |k: u64| f.l2().ring().owners(k, 2);
    let s = f.stats();
    use std::sync::atomic::Ordering::Relaxed;
    json!({
        "fleet": {"instances": 3, "l1": "w-tinylfu, 1,000 entries, TTL 10 s", "l2": "3 nodes, 2 copies",
                  "catalog": 100},
        "l2_owners": {"42": owners(42), "500": owners(500)},
        "reads": steps,
        "writes": [write_42, write_500],
        "totals": {"from_l1": s.from_l1.load(Relaxed), "from_l2": s.from_l2.load(Relaxed),
                   "from_db": s.from_db.load(Relaxed), "db_reads": f.db().reads(),
                   "l2_requests": f.l2().total_requests()},
    })
}

/// Example 2: near-cache consistency on a virtual clock.
pub fn invalidation() -> Value {
    json!({
        "broadcast": broadcast(),
        "slow_fill_race": slow_fill_race(),
        "l2_fill_race": l2_fill_race(),
        "read_your_writes": read_your_writes(),
        "reordered_messages": reordered(),
    })
}

/// 50 instances hold key 7 at version 1; instance 0 writes version 2 at
/// 1 s; the bus delivers after 1 ms + an exponential tail (mean 4 ms) and
/// loses the message to instance 17. Every instance reads the key every
/// millisecond (a miss refetches the new version). How long does each one
/// keep serving version 1?
fn broadcast() -> Value {
    let n = 50;
    let l1cfg = L1Config {
        capacity: 1_000,
        ..L1Config::default()
    };
    let mut l1s: Vec<NearCache<u32>> = (0..n)
        .map(|i| {
            NearCache::new(L1Config {
                seed: 100 + i as u64,
                ..l1cfg.clone()
            })
        })
        .collect();
    for c in &mut l1s {
        c.put(7, 1, Some(1), 8, 0);
    }
    let mut bus = Bus::new(
        BusConfig {
            loss: 0.0,
            ..BusConfig::default()
        },
        n,
    );
    bus.drop_next(17, 1);
    let write_at = S;
    l1s[0].put(7, 2, Some(2), 8, write_at); // the writer's own L1
    let mut plan = bus.publish(
        Invalidation {
            key: 7,
            version: 2,
            from: 0,
        },
        write_at,
    );
    plan.sort_by_key(|(_, at)| at.unwrap_or(u64::MAX));
    let expiry_17_us = l1s[17].peek(7).map_or(0, |e| e.expires_us);
    let mut last_stale = vec![None::<u64>; n];
    let mut reads = 0u64;
    let mut stale_reads = 0u64;
    let mut next = 0;
    let mut t = write_at;
    while t <= write_at + 12 * S {
        while next < plan.len() && plan[next].1.is_some_and(|at| at <= t) {
            let (i, _) = plan[next];
            l1s[i].invalidate(7, 2, t);
            next += 1;
        }
        for (i, c) in l1s.iter_mut().enumerate() {
            reads += 1;
            match c.get(7, t) {
                Some((1, _)) => {
                    stale_reads += 1;
                    last_stale[i] = Some(t);
                }
                Some(_) => {}
                None => {
                    c.put(7, 2, Some(2), 8, t);
                }
            }
        }
        t += MS;
    }
    let mut windows: Vec<u64> = (1..n)
        .filter(|&i| i != 17)
        .map(|i| last_stale[i].map_or(0, |ls| (ls - write_at) / MS + 1))
        .collect();
    windows.sort_unstable();
    let lost_window_ms = last_stale[17].map_or(0, |ls| (ls - write_at) / MS + 1);
    let bound_ms = (l1cfg.ttl_ms as f64 * (1.0 + l1cfg.jitter)) as u64;
    json!({
        "instances": n, "write_at_ms": write_at / MS,
        "bus": {"base_delay_ms": 1, "mean_extra_delay_ms": 4, "lost_to_instance": 17},
        "delivered_window_ms": {
            "min": windows[0], "median": windows[windows.len() / 2],
            "p99": windows[(windows.len() * 99).div_ceil(100) - 1], "max": *windows.last().unwrap(),
        },
        "writer_window_ms": last_stale[0].map_or(0, |ls| (ls - write_at) / MS + 1),
        "lost_message_window_ms": lost_window_ms,
        "lost_message_bound_ms": bound_ms,
        "within_bound": lost_window_ms <= bound_ms,
        "instance_17_entry_expired_at_ms": expiry_17_us / MS,
        "stale_reads": stale_reads,
        "reads": reads,
    })
}

/// A fetch of version 1 starts before a write of version 2 and finishes
/// after the invalidation. Versioned: refused (the floor). Unversioned:
/// stored, stale until the TTL.
fn slow_fill_race() -> Value {
    let run = |versioned: bool| {
        let mut c: NearCache<u32> = NearCache::new(L1Config {
            versioned,
            jitter: 0.0,
            ..L1Config::default()
        });
        let mut trace = Vec::new();
        assert!(c.get(7, 0).is_none());
        trace.push(
            json!({"t_ms": 0, "event": "read misses; fetch of version 1 from L2 starts (2 ms)"}),
        );
        let applied = c.invalidate(7, 2, MS);
        trace.push(
            json!({"t_ms": 1, "event": "invalidation for version 2 arrives",
                          "removed_an_entry": applied, "floor_kept": c.floors() > 0}),
        );
        let out = c.put(7, 1, Some(1), 8, 2 * MS);
        trace.push(json!({"t_ms": 2, "event": "fetch returns version 1",
                          "outcome": match out { PutOutcome::Stored => "stored", PutOutcome::RejectedOlder => "rejected (older than the floor)", PutOutcome::Skipped => "skipped" }}));
        // Read every 10 ms until the new version is seen (a miss refetches v2).
        let mut t = 3 * MS;
        let mut stale_until = 0;
        loop {
            match c.get(7, t) {
                Some((1, _)) => stale_until = t,
                Some(_) => break,
                None => {
                    c.put(7, 2, Some(2), 8, t);
                }
            }
            t += 10 * MS;
        }
        json!({"versioned": versioned, "trace": trace,
               "stale_until_ms": stale_until / MS, "fresh_from_ms": t / MS})
    };
    json!([run(true), run(false)])
}

/// The same race in L2: a cache fill of version 1 (read from the database
/// before the write) reaches L2 after the writer set version 2.
fn l2_fill_race() -> Value {
    let run = |versioned: bool| {
        let mut l2: L2Cluster<u32> = L2Cluster::new(L2Config {
            nodes: 3,
            capacity_per_node: 100,
            replicas: 2,
            versioned,
            jitter: 0.0,
            ..L2Config::default()
        });
        let miss = l2.get(7, 0).found.is_none();
        let w2 = l2.set(7, 2, Some(2), 8, MS);
        let w1 = l2.set(7, 1, Some(1), 8, 3 * MS);
        let after = l2.get(7, 4 * MS).found.map(|(v, _)| v);
        json!({"versioned": versioned, "reader_missed_at_0_ms": miss,
               "writer_set_v2_at_1_ms_on_owners": w2.stored,
               "late_fill_v1_at_3_ms": {"stored": w1.stored, "rejected_older": w1.rejected_older},
               "l2_serves_version": after,
               "stale_for_every_instance_until_ms": if after == Some(1) { 300_000 } else { 0 }})
    };
    json!([run(true), run(false)])
}

/// The writer reads its own write: with local write-through it sees it at
/// once; without, its L1 keeps the old version (the bus does not deliver
/// to the writer) until the TTL.
fn read_your_writes() -> Value {
    let run = |local: bool| {
        let f: Fleet<String> = Fleet::new(
            FleetConfig {
                instances: 2,
                catalog: 100,
                local_write_through: local,
                l1: Some(L1Config {
                    jitter: 0.0,
                    ..L1Config::default()
                }),
                ..FleetConfig::default()
            },
            |id| format!("item-{id} v1"),
        );
        f.read(0, 9, 0);
        f.write(0, 9, "item-9 v2".into(), MS);
        let r = f.read(0, 9, 2 * MS);
        let later = f.read(0, 9, 10 * S + MS);
        json!({"local_write_through": local, "writer_reads_version": r.version,
               "source": r.source.as_str(), "after_ttl_reads_version": later.version})
    };
    json!([run(true), run(false)])
}

/// Messages for versions 3, 2 and 3 again arrive in that order at an
/// instance holding version 3 (after it refetched).
fn reordered() -> Value {
    let mut c: NearCache<u32> = NearCache::new(L1Config::default());
    c.put(7, 1, Some(1), 8, 0);
    let mut out = Vec::new();
    for (t, v) in [(1, 3u64), (2, 2), (3, 3)] {
        if t == 2 {
            c.put(7, 3, Some(3), 8, 2 * MS - 1);
        }
        let removed = c.invalidate(7, v, t * MS);
        out.push(
            json!({"t_ms": t, "message_version": v, "held_before": if t == 1 { 1 } else { 3 },
                        "removed": removed}),
        );
    }
    json!({"events": out, "ignored": c.stats().invalidations_ignored,
           "held_at_end": c.peek(7).map(|e| e.version)})
}

/// A single-instance trace from the load-test workload (200,000 reads).
fn single_trace(crawler_share: f64) -> Vec<u64> {
    let w = Workload {
        instances: 1,
        rate_per_instance: 1_000.0,
        duration_ms: 200_000,
        crawler_share,
        write_share: 0.0,
        ..standard_workload()
    };
    generate(&w).iter().map(|o| o.key).collect()
}

fn policy_hits(trace: &[u64], policy: Policy, size: usize) -> (u64, u64) {
    let mut c: NearCache<()> = NearCache::new(L1Config {
        capacity: size,
        policy,
        ttl_ms: 1_000_000_000,
        jitter: 0.0,
        ..L1Config::default()
    });
    let mut hits = 0;
    for &k in trace {
        if c.get(k, 0).is_some() {
            hits += 1;
        } else {
            c.put(k, 1, Some(()), 1, 0);
        }
    }
    (hits, c.stats().rejected_admission)
}

/// Example 3: LRU, segmented LRU and W-TinyLFU on the same trace, by size
/// and by how much one-off (crawler) traffic it carries. No TTL: this is
/// about eviction and admission only.
pub fn admission() -> Value {
    let trace = single_trace(0.05);
    let sd = stack_distances(&trace);
    let sizes = [250usize, 500, 1_000, 2_000, 4_000];
    let by_size: Vec<Value> = sizes
        .iter()
        .map(|&s| {
            let (lru, _) = policy_hits(&trace, Policy::Lru, s);
            let (slru, _) = policy_hits(&trace, Policy::Slru, s);
            let (tiny, rej) = policy_hits(&trace, Policy::WTinyLfu, s);
            json!({"size": s, "lru_pct": pct(lru, trace.len() as u64),
                   "slru_pct": pct(slru, trace.len() as u64),
                   "w_tinylfu_pct": pct(tiny, trace.len() as u64),
                   "mattson_lru_pct": pct(sd.hits(s), trace.len() as u64),
                   "mattson_equals_lru": sd.hits(s) == lru,
                   "w_tinylfu_rejected_admissions": rej})
        })
        .collect();
    let scan: Vec<Value> = [0.0, 0.05, 0.2, 0.5]
        .iter()
        .map(|&share| {
            let t = single_trace(share);
            let n = t.len() as u64;
            json!({"crawler_share_pct": (share * 100.0) as u64,
                   "lru_pct": pct(policy_hits(&t, Policy::Lru, 1_000).0, n),
                   "slru_pct": pct(policy_hits(&t, Policy::Slru, 1_000).0, n),
                   "w_tinylfu_pct": pct(policy_hits(&t, Policy::WTinyLfu, 1_000).0, n)})
        })
        .collect();
    json!({
        "trace": {"reads": trace.len(), "distinct": sd.distinct(),
                  "best_possible_pct": round_to(100.0 * sd.max_hit_ratio(), 2),
                  "mix": "Zipf s = 1.0 over 100,000 items, 5% crawler (uniform), 1% missing ids"},
        "by_size": by_size,
        "scan_resistance_at_1000": scan,
    })
}

/// Example 4: per-level sizing from hit-ratio curves. Under a Zipf
/// workload each doubling of L1 adds about the same number of points (the
/// curve is close to a straight line in log(size)), so there is no knee:
/// L1 is sized by a memory budget per instance and the value of each
/// doubling is shown. L2 is then sized against a database budget, from the
/// curve of the stream of L1 misses (what L2 actually sees).
pub fn sizing() -> Value {
    let w = standard_workload();
    let ops = generate(&w);
    let global = read_trace(&ops);
    let one: Vec<u64> = global
        .iter()
        .filter(|(i, _)| *i == 0)
        .map(|(_, k)| *k)
        .collect();
    let reads_per_s = global.len() as f64 / (w.duration_ms as f64 / 1000.0);
    let entry = w.value_bytes as u64 + 96;
    let l1_budget_bytes = 1_200_000u64;
    let l1_sizes = [125usize, 250, 500, 1_000, 2_000, 4_000, 8_000];
    let l1_size = *l1_sizes
        .iter()
        .rfind(|&&s| s as u64 * entry <= l1_budget_bytes)
        .expect("a size fits");
    let l2_sizes = [5_000usize, 10_000, 20_000, 30_000, 45_000, 60_000, 90_000];
    let budget = 5_000.0;
    // L1 starts cold (as after a deploy) and is sized from instance 0's trace.
    let (s, l1, _) = size_levels(
        &one,
        &global,
        w.instances,
        reads_per_s,
        &[l1_size],
        &l2_sizes,
        0.0,
        budget,
    );
    // L2 is long-lived: like the load test, it starts with the 40,000
    // hottest items, so those accesses only warm the stack.
    let prewarm = 40_000u64;
    let mut l2_trace: Vec<u64> = (1..=prewarm).rev().collect();
    l2_trace.extend(l1_miss_stream(&global, w.instances, l1_size));
    let l2 = stack_distances_after(&l2_trace, prewarm as usize);
    let l2_size = *l2_sizes
        .iter()
        .find(|&&x| s.l2_reads_per_s * (1.0 - l2.hit_ratio(x)) <= budget)
        .unwrap_or(l2_sizes.last().expect("sizes"));
    let l2_cold = l2.hit_ratio(l2_size);
    let l1_curve: Vec<Value> = l1_sizes
        .iter()
        .map(|&x| {
            let saved_per_s = reads_per_s * l1.hit_ratio(x);
            json!({"size": x, "hit_pct": round_to(100.0 * l1.hit_ratio(x), 2),
                   "mb_per_instance": round_to((x as u64 * entry) as f64 / 1e6, 2),
                   "l2_reads_saved_per_s": saved_per_s.round() as u64,
                   "gain_from_doubling_pts": round_to(100.0 * (l1.hit_ratio(2 * x) - l1.hit_ratio(x)), 2)})
        })
        .collect();
    let l2_curve: Vec<Value> = l2_sizes
        .iter()
        .map(|&x| {
            let db = s.l2_reads_per_s * (1.0 - l2.hit_ratio(x));
            json!({"size": x, "hit_pct": round_to(100.0 * l2.hit_ratio(x), 2),
                   "db_reads_per_s": db.round() as u64, "within_budget": db <= budget})
        })
        .collect();
    let exact: Vec<Value> = [250usize, 1_000, 4_000]
        .iter()
        .map(|&x| json!({"size": x, "mattson": l1.hits(x), "lru": lru_hits(&one, x)}))
        .collect();
    let l2_entries = l2_size as u64 * 2;
    json!({
        "workload": {"reads": global.len(), "reads_per_s": reads_per_s.round() as u64,
                     "instance_0_reads": one.len(), "instances": w.instances,
                     "entry_bytes": entry},
        "l1_curve_instance_0": l1_curve,
        "l1_best_possible_pct": round_to(100.0 * l1.max_hit_ratio(), 2),
        "l1_rule": "largest size that fits 1.2 MB per instance",
        "l1_size": s.l1_size,
        "l1_hit_pct_fleet": round_to(100.0 * s.l1_hit_ratio, 2),
        "l2_curve_on_l1_misses": l2_curve,
        "l2_rule": "smallest size that keeps database reads under the budget",
        "l2_reads_per_s": s.l2_reads_per_s.round() as u64,
        "db_budget_per_s": budget as u64,
        "l2_warm_start": "40,000 hottest items preloaded",
        "l2_size": l2_size,
        "l2_hit_pct": round_to(100.0 * l2_cold, 2),
        "db_reads_per_s": (s.l2_reads_per_s * (1.0 - l2_cold)).round() as u64,
        "cold_start_l2_curve_same_sizes": l2_sizes.iter().map(|&x| json!({"size": x, "hit_pct": round_to(100.0 * s_cold_ratio(&global, w.instances, l1_size, x), 2)})).collect::<Vec<_>>(),
        "memory": {
            "l1_mb_per_instance": round_to((s.l1_size as u64 * entry) as f64 / 1e6, 2),
            "l1_mb_fleet": round_to((s.l1_size as u64 * entry * w.instances as u64) as f64 / 1e6, 1),
            "l2_entries_with_2_copies": l2_entries,
            "l2_mb_cluster": round_to((l2_entries * entry) as f64 / 1e6, 1),
            "l2_mb_per_node_6_nodes": round_to((l2_entries * entry) as f64 / 6e6, 1),
        },
        "mattson_vs_lru_exact": exact,
    })
}

/// The L2 hit ratio at `size` when L2 starts empty.
fn s_cold_ratio(global: &[(u16, u64)], instances: usize, l1_size: usize, size: usize) -> f64 {
    stack_distances(&l1_miss_stream(global, instances, l1_size)).hit_ratio(size)
}

/// Example 5: TTL jitter and negative caching.
pub fn expiry() -> Value {
    // 10,000 keys loaded at t = 0 with a 60 s TTL: when do they expire?
    let spread = |jitter: f64| {
        let mut l2: L2Cluster<()> = L2Cluster::new(L2Config {
            nodes: 1,
            capacity_per_node: 20_000,
            replicas: 1,
            ttl_ms: 60_000,
            jitter,
            ..L2Config::default()
        });
        for k in 1..=10_000 {
            l2.set(k, 1, Some(()), 0, 0);
        }
        let mut per_s = std::collections::BTreeMap::new();
        for k in 1..=10_000 {
            let s = l2.peek(0, k).expect("held").expires_us / S;
            *per_s.entry(s).or_insert(0u64) += 1;
        }
        let peak = per_s.values().copied().max().unwrap_or(0);
        let (first, last) = (*per_s.keys().next().unwrap(), *per_s.keys().last().unwrap());
        json!({"jitter_pct": (jitter * 100.0).round() as u64, "first_second": first, "last_second": last,
               "seconds_with_expiries": per_s.len(), "peak_reloads_in_one_second": peak,
               "per_second": per_s.iter().map(|(s, n)| json!([s, n])).collect::<Vec<_>>()})
    };
    // 20,000 reads of 1,000 missing ids from 50 instances over 10 s.
    let negative = |l1_neg_ms: u64, l2_neg_ms: u64| {
        let f: Fleet<String> = Fleet::new(
            FleetConfig {
                instances: 50,
                catalog: 100_000,
                l1: Some(L1Config {
                    negative_ttl_ms: l1_neg_ms,
                    ..L1Config::default()
                }),
                l2: L2Config {
                    negative_ttl_ms: l2_neg_ms,
                    nodes: 3,
                    capacity_per_node: 10_000,
                    ..L2Config::default()
                },
                ..FleetConfig::default()
            },
            |id| id.to_string(),
        );
        let mut rng = multi_level_cache::rng::SplitMix64::new(77);
        for n in 0..20_000u64 {
            let t = n * 500; // 2,000 reads per second
            f.read(rng.below(50) as usize, 200_000 + rng.below(1_000), t);
        }
        json!({"l1_negative_ttl_ms": l1_neg_ms, "l2_negative_ttl_ms": l2_neg_ms,
               "db_reads": f.db().reads()})
    };
    // A negative entry must not hide an item created later.
    let f: Fleet<String> = Fleet::new(
        FleetConfig {
            instances: 3,
            catalog: 10,
            ..FleetConfig::default()
        },
        |id| id.to_string(),
    );
    for i in 0..3 {
        f.read(i, 99, 0);
    }
    let before: Vec<Value> = (0..3)
        .map(|i| json!(f.read(i, 99, MS).source.as_str()))
        .collect();
    let (v, _) = f.write(1, 99, "created".into(), 2 * MS);
    let after: Vec<Value> = (0..3)
        .map(|i| {
            let r = f.read(i, 99, 3 * MS);
            json!({"instance": i, "version": r.version, "source": r.source.as_str(),
                   "found": r.value.is_some()})
        })
        .collect();
    json!({
        "ttl_jitter_10000_keys_ttl_60s": [spread(0.0), spread(0.1), spread(0.2)],
        "negative_caching_20000_reads_of_1000_missing_ids": [
            negative(0, 0), negative(2_000, 0), negative(0, 30_000), negative(2_000, 30_000)],
        "created_after_negative_entry": {"reads_before_write": before, "write_version": v,
                                          "reads_after_write": after},
    })
}

fn report_json(r: &SimReport) -> Value {
    json!({
        "name": r.name,
        "reads": r.reads, "writes": r.writes,
        "l1_hit_pct": r.l1_hit_pct(), "l2_hit_pct": r.l2_hit_pct(), "db_read_pct": r.db_read_pct(),
        "coalesced": r.coalesced,
        "l2_requests_per_s": r.l2_requests_per_sec(), "l2_timeouts": r.l2_timeouts,
        "db_qps": r.db_qps(), "db_peak_qps": r.db_peak_qps(),
        "p50_us": r.p50_us, "p95_us": r.p95_us, "p99_us": r.p99_us, "max_us": r.max_us,
        "stale_reads": r.stale_reads, "stale_per_million": r.stale_per_million(),
        "stale_max_ms": r.stale_max_ms, "stale_p99_ms": r.stale_p99_ms,
        "invalidations": r.invalidations, "invalidations_lost": r.invalidations_lost,
        "fills_rejected_older": r.fills_rejected_older,
        "admission_rejected": r.admission_rejected,
        "l1_kb_per_instance": r.l1_bytes_per_instance / 1000,
        "l2_entries": r.l2_entries,
        "l2_hottest_node_pct": r.l2_hottest_node_pct,
        "db_reads_per_s": r.db_reads_per_s,
        "l2_requests_per_s_series": r.l2_requests_per_s,
        "p99_us_per_s": r.p99_us_per_s,
        "stale_per_s": r.stale_per_s,
    })
}

fn workload_json(w: &Workload) -> Value {
    let lat = Latency::default();
    json!({
        "instances": w.instances, "requests_per_s_per_instance": w.rate_per_instance,
        "duration_ms": w.duration_ms, "catalog": w.catalog, "zipf_s": w.zipf_s,
        "crawler_pct": w.crawler_share * 100.0, "missing_pct": w.missing_share * 100.0,
        "write_pct": w.write_share * 100.0, "write_keys": w.write_keys,
        "value_bytes": w.value_bytes, "seed": w.seed,
        "latency": {"l1_us": lat.l1_us, "l2_rtt_us": format!("{} + exp(mean {})", lat.l2_rtt_base_us, lat.l2_rtt_mean_extra_us),
                    "l2_timeout_us": lat.l2_timeout_us, "db_connections": lat.db_servers,
                    "db_query_us": format!("{} + exp(mean {})", lat.db_base_us, lat.db_mean_extra_us),
                    "bus_delay_us": format!("{} + exp(mean {})", lat.bus.base_delay_us, lat.bus.mean_extra_delay_us),
                    "bus_loss_pct": lat.bus.loss * 100.0},
    })
}

/// Example 6: an L2 node dies (the one holding the hottest key) and comes
/// back empty; plus what adding or removing a node moves.
pub fn l2_failure() -> Value {
    let (w, reports) = run_failure();
    let configs = multi_level_cache::sim::failure_configs();
    let f = configs[0].failure.expect("failure");
    let six = Ring::with_nodes(6, 128);
    let mut seven = six.clone();
    seven.add(6);
    let mut five = six.clone();
    five.remove(5);
    let keys = 1..=100_000u64;
    let mod_moved = keys.clone().filter(|k| k % 6 != k % 7).count();
    json!({
        "workload": workload_json(&w),
        "failure": {"node": f.node, "dies_at_ms": f.at_ms, "back_empty_at_ms": f.recover_ms,
                    "detect_ms": configs[0].l2.detect_ms, "hottest_key_owner": six.primary(1)},
        "configs": reports.iter().map(report_json).collect::<Vec<_>>(),
        "rebalance_100000_keys": {
            "add_7th_node_moved_pct": round_to(100.0 * Ring::moved_fraction(&six, &seven, keys.clone()), 2),
            "remove_a_node_moved_pct": round_to(100.0 * Ring::moved_fraction(&six, &five, keys.clone()), 2),
            "hash_mod_6_to_7_moved_pct": pct(mod_moved as u64, 100_000),
        },
    })
}

/// The load-test simulation (`make load-test`).
pub fn loadtest() -> Value {
    let (w, reports) = run_standard();
    json!({
        "workload": workload_json(&w),
        "l1": "1,000 entries per instance, TTL 10 s +-10%, negative entries 2 s",
        "l2": "6 nodes x 15,000 entries, 2 copies, TTL 300 s +-10%, 40,000 hottest items preloaded",
        "configs": reports.iter().map(report_json).collect::<Vec<_>>(),
    })
}
