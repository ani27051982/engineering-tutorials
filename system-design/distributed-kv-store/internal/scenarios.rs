//! The deterministic scripts behind the regression golden files.
//!
//! `cmd/golden` (`make golden`) writes their output to
//! `tests/regression/golden/`, and the regression suite runs them again and
//! compares. Both include this one file (`#[path = ...] mod scenarios;`), so
//! the generator and the tests can never drift apart.
//!
//! Author: Animesh Kumar Dubey

use kvstore::cluster::{Cluster, Config, Consistency, ReadReport, SyncReport, WriteReport};
use kvstore::engine::{Engine, EngineConfig};
use kvstore::failure::{evaluate, Detector, DetectorRun, PhiAccrual, TimeoutDetector};
use kvstore::hash::hash_str;
use kvstore::loadsim::{
    simulate, standard_configs, standard_storage_benches, storage_bench, SimReport, StorageReport,
};
use kvstore::node::Versioned;
use kvstore::ring::Ring;
use kvstore::rng::{SplitMix64, Zipf};
use kvstore::vclock::{Causality, VClock};
use serde_json::{json, Value};
use std::collections::BTreeMap;

/// The five nodes every scenario uses.
pub const NODES: [&str; 5] = ["a", "b", "c", "d", "e"];

/// Every golden file: (name without .json, content).
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("ring", ring()),
        ("quorum", quorum()),
        ("vector_clocks", vector_clocks()),
        ("hinted_handoff", hinted_handoff()),
        ("read_repair", read_repair()),
        ("anti_entropy", anti_entropy()),
        ("storage_engine", storage_engine()),
        ("consistency", consistency()),
        ("failure_detector", failure_detector()),
        ("rebalance", rebalance()),
        ("load_test", load_test()),
    ]
}

fn cluster(cfg: Config) -> Cluster {
    Cluster::new(cfg, &NODES).expect("valid scenario config")
}

fn write_json(w: &WriteReport) -> Value {
    json!({"coordinator": w.coordinator, "clock": w.clock.to_string(), "acks": w.acks, "written": w.written,
           "hinted": w.hinted.iter().map(|(h, f)| json!({"holder": h, "for": f})).collect::<Vec<_>>(),
           "missed": w.missed})
}

fn read_json(r: &ReadReport) -> Value {
    json!({"values": r.versions.iter().map(|v| v.value.clone()).collect::<Vec<_>>(),
           "context": r.context.to_string(), "answered_by": r.answered_by, "repaired": r.repaired})
}

fn keys(n: usize) -> Vec<String> {
    (0..n).map(|i| format!("key-{i:04}")).collect()
}

/// Placement, balance by number of virtual nodes, and keys moved when a
/// sixth node joins.
pub fn ring() -> Value {
    let ring = Ring::with_nodes(64, &NODES);
    let placement: Vec<Value> = (1..=6)
        .map(|i| {
            let k = format!("user:{i}");
            json!({"key": k, "point": Ring::key_point(&k).to_string(), "preference_list": ring.preference_list(&k, 3)})
        })
        .collect();

    let sample = keys(10_000);
    let balance: Vec<Value> = [1usize, 8, 64, 256]
        .iter()
        .map(|&v| {
            let r = Ring::with_nodes(v, &NODES);
            let mut counts: BTreeMap<String, u64> =
                NODES.iter().map(|n| (n.to_string(), 0)).collect();
            for k in &sample {
                *counts.get_mut(&r.owner(k).unwrap()).unwrap() += 1;
            }
            let max = *counts.values().max().unwrap();
            let min = *counts.values().min().unwrap();
            json!({"vnodes": v, "keys_per_node": counts, "max": max, "min": min,
                   "max_over_mean_pct": max * 100 * NODES.len() as u64 / sample.len() as u64})
        })
        .collect();

    let mut grown = ring.clone();
    grown.add("f");
    let mut moved = 0;
    let mut moved_not_to_f = 0;
    let mut moved_mod = 0;
    for k in &sample {
        let (old, new) = (ring.owner(k).unwrap(), grown.owner(k).unwrap());
        if old != new {
            moved += 1;
            if new != "f" {
                moved_not_to_f += 1;
            }
        }
        if hash_str(k) % 5 != hash_str(k) % 6 {
            moved_mod += 1;
        }
    }

    // A small ring for the diagram: 3 nodes, 4 points each, and the first
    // three keys user:1, user:2, ... that have three different owners.
    let small = Ring::with_nodes(4, &["a", "b", "c"]);
    let mut owners = Vec::new();
    let mut small_keys = Vec::new();
    for i in 1.. {
        let k = format!("user:{i}");
        let p = small.preference_list(&k, 2);
        if !owners.contains(&p[0]) {
            owners.push(p[0].clone());
            small_keys.push(
                json!({"key": k, "point": Ring::key_point(&k).to_string(), "preference_list": p}),
            );
        }
        if small_keys.len() == 3 {
            break;
        }
    }

    json!({
        "nodes": NODES, "vnodes": 64, "n": 3,
        "placement": placement,
        "balance_10000_keys": balance,
        "add_sixth_node": {"keys": sample.len(), "moved_consistent_hash": moved, "moved_to_other_nodes": moved_not_to_f,
                            "moved_hash_mod_n": moved_mod},
        "small_ring": {"nodes": ["a", "b", "c"], "vnodes": 4, "n": 2,
                       "points": small.points().iter().map(|(p, n)| json!({"point": p.to_string(), "node": n})).collect::<Vec<_>>(),
                       "keys": small_keys},
    })
}

/// Availability of reads and writes by R, W and failed replicas, and
/// whether a read sees the latest write: the R + W > N rule, and how a
/// sloppy quorum bends it.
pub fn quorum() -> Value {
    let key = "k";
    // 1. Availability with hinted handoff on (sloppy quorum).
    let mut availability = Vec::new();
    for (r, w) in [(1usize, 1usize), (1, 3), (2, 2), (3, 1), (3, 3)] {
        for down in 0..=2usize {
            let mut c = cluster(Config {
                r,
                w,
                ..Config::default()
            });
            let prefs = c.preference_list(key);
            for p in prefs.iter().take(down) {
                c.fail(p).unwrap();
            }
            let wr = c.put(key, "v", &VClock::new());
            let rd = c.get(key);
            availability.push(json!({"n": 3, "r": r, "w": w, "replicas_down": down,
                "write_ok": wr.is_ok(), "write_acks": wr.as_ref().map(|x| x.acks).unwrap_or(0),
                "hinted": wr.as_ref().map(|x| x.hinted.len()).unwrap_or(0),
                "read_ok": rd.is_ok()}));
        }
    }

    // 2. Strict quorum (no stand-ins): the write reaches exactly W replicas,
    //    the ones a read asks first missed it. Fresh iff R + W > N.
    let mut freshness = Vec::new();
    for r in 1..=3usize {
        for w in 1..=3usize {
            let mut c = cluster(Config {
                r,
                w,
                hinted_handoff: false,
                read_repair: false,
                ..Config::default()
            });
            let prefs = c.preference_list(key);
            let v1 = c.put(key, "v1", &VClock::new()).unwrap();
            for p in prefs.iter().take(3 - w) {
                c.fail(p).unwrap();
            }
            let v2 = c.put(key, "v2", &v1.clock).unwrap();
            for p in &prefs {
                c.recover(p).unwrap();
            }
            let got = c.get(key).unwrap();
            freshness.push(json!({"n": 3, "r": r, "w": w, "r_plus_w_gt_n": r + w > 3, "write_reached": v2.written.len(),
                                  "read_returned": got.values(), "fresh": got.values() == vec!["v2"]}));
        }
    }

    // 3. Sloppy quorum: R = W = 2 but both acks of the overlap are hints.
    let mut c = cluster(Config::default());
    let prefs = c.preference_list(key);
    let v1 = c.put(key, "v1", &VClock::new()).unwrap();
    c.fail(&prefs[0]).unwrap();
    c.fail(&prefs[1]).unwrap();
    let v2 = c.put(key, "v2", &v1.clock).unwrap();
    c.recover(&prefs[0]).unwrap();
    c.recover(&prefs[1]).unwrap();
    let mut handed_off = c.clone(); // the same cluster, but hints delivered first
    handed_off.handoff();
    let before = c.get(key).unwrap();
    let after_handoff = handed_off.get(key).unwrap();
    json!({
        "key": key, "preference_list": prefs,
        "availability_with_hinted_handoff": availability,
        "freshness_strict_quorum": freshness,
        "sloppy_quorum": {"r": 2, "w": 2, "down_during_write": [prefs[0], prefs[1]], "write": write_json(&v2),
                          "read_before_handoff": read_json(&before), "read_after_handoff": read_json(&after_handoff)},
    })
}

/// Two clients update a shopping cart from the same read: siblings, then a
/// merging write.
pub fn vector_clocks() -> Value {
    let mut c = cluster(Config::default());
    let key = "cart:alice";
    let prefs = c.preference_list(key);
    let mut steps = Vec::new();
    let w0 = c.put(key, "milk", &VClock::new()).unwrap();
    steps.push(json!({"step": "client 1 adds milk (no context)", "write": write_json(&w0)}));
    let read1 = c.get(key).unwrap();
    steps.push(json!({"step": "clients 1 and 2 both read", "read": read_json(&read1)}));
    let x = c
        .put_via(&prefs[0], key, "milk,eggs", &read1.context)
        .unwrap();
    steps.push(
        json!({"step": format!("client 1 adds eggs via {}", prefs[0]), "write": write_json(&x)}),
    );
    let y = c
        .put_via(&prefs[1], key, "milk,bread", &read1.context)
        .unwrap();
    steps.push(
        json!({"step": format!("client 2 adds bread via {}", prefs[1]), "write": write_json(&y)}),
    );
    let read2 = c.get(key).unwrap();
    steps.push(json!({"step": "a read returns both siblings", "read": read_json(&read2)}));
    let merged = c.put(key, "milk,eggs,bread", &read2.context).unwrap();
    steps.push(json!({"step": "client merges the siblings and writes with the merged context", "write": write_json(&merged)}));
    let read3 = c.get(key).unwrap();
    steps.push(json!({"step": "one version again", "read": read_json(&read3)}));
    let name = |c: Causality| format!("{c:?}").to_lowercase();
    json!({"key": key, "preference_list": prefs, "steps": steps,
           "eggs_vs_bread": name(x.clock.compare(&y.clock)),
           "merged_vs_eggs": name(merged.clock.compare(&x.clock)),
           "merged_vs_bread": name(merged.clock.compare(&y.clock))})
}

/// A replica is down during a write: a stand-in keeps a hint and hands it
/// over when the replica recovers.
pub fn hinted_handoff() -> Value {
    let mut c = cluster(Config::default());
    let key = "user:42";
    let walk = c.ring().walk(key);
    c.fail(&walk[1]).unwrap();
    let w = c.put(key, "Ada", &VClock::new()).unwrap();
    let hints_held: BTreeMap<String, usize> = c
        .nodes()
        .map(|n| (n.name().to_string(), n.hints().len()))
        .collect();
    let read_while_down = c.get(key).unwrap();
    let handoff_while_down = c.handoff().len();
    c.recover(&walk[1]).unwrap();
    let delivered: Vec<Value> = c
        .handoff()
        .iter()
        .map(|d| json!({"from": d.from, "to": d.to, "key": d.key}))
        .collect();
    let replica_after: Vec<Option<String>> = c
        .node(&walk[1])
        .unwrap()
        .versions(key)
        .into_iter()
        .map(|v| v.value)
        .collect();
    json!({"key": key, "ring_walk": walk, "preference_list": &walk[..3], "failed": walk[1],
           "write": write_json(&w), "hints_held": hints_held, "read_while_down": read_json(&read_while_down),
           "handoff_while_still_down": handoff_while_down, "delivered_after_recovery": delivered,
           "replica_after_handoff": replica_after})
}

/// A replica that missed a write is fixed by the next read.
pub fn read_repair() -> Value {
    let mut c = cluster(Config {
        hinted_handoff: false,
        ..Config::default()
    });
    let key = "user:7";
    let prefs = c.preference_list(key);
    let v1 = c.put(key, "v1", &VClock::new()).unwrap();
    c.fail(&prefs[2]).unwrap();
    let v2 = c.put(key, "v2", &v1.clock).unwrap();
    c.recover(&prefs[2]).unwrap();
    let stale: Vec<Option<String>> = c
        .node(&prefs[2])
        .unwrap()
        .versions(key)
        .into_iter()
        .map(|v| v.value)
        .collect();
    let first = c.get(key).unwrap();
    let second = c.get(key).unwrap();
    json!({"key": key, "preference_list": prefs, "missed_the_write": prefs[2], "write_v2": write_json(&v2),
           "stale_replica_before": stale, "first_read": read_json(&first), "second_read": read_json(&second)})
}

fn sync_json(r: &SyncReport) -> Value {
    json!({"a": r.a, "b": r.b, "shared_keys": r.shared_keys, "hashes_compared": r.hashes_compared,
           "differing_leaves": r.differing_leaves, "keys_in_differing_leaves": r.keys_in_differing_leaves,
           "repaired": r.repaired_keys.len()})
}

/// Build a cluster of 1,000 keys where node c missed every 25th update.
fn diverged(depth: u32) -> (Cluster, usize) {
    let mut c = cluster(Config {
        hinted_handoff: false,
        read_repair: false,
        merkle_depth: depth,
        ..Config::default()
    });
    for k in keys(1000) {
        c.put(&k, "v1", &VClock::new()).unwrap();
    }
    c.fail("c").unwrap();
    let mut missed = 0;
    for k in keys(1000).iter().step_by(25) {
        let ctx = c.get(k).unwrap().context;
        c.put(k, "v2", &ctx).unwrap();
        if c.preference_list(k).iter().any(|n| n == "c") {
            missed += 1;
        }
    }
    c.recover("c").unwrap();
    (c, missed)
}

/// Merkle-tree anti-entropy: one sweep repairs node c; a second finds
/// nothing; a wiped node is rebuilt; and the leaf-count trade-off.
pub fn anti_entropy() -> Value {
    let (mut c, missed) = diverged(6);
    let sweep = c.anti_entropy_all();
    let repaired_keys: std::collections::BTreeSet<&String> =
        sweep.iter().flat_map(|r| &r.repaired_keys).collect();
    let total = |s: &[SyncReport], f: fn(&SyncReport) -> usize| s.iter().map(f).sum::<usize>();
    let second = c.anti_entropy_all();

    let mut fresh = cluster(Config::default());
    for k in keys(1000) {
        fresh.put(&k, "v1", &VClock::new()).unwrap();
    }
    let held = fresh.node("d").unwrap().len();
    fresh.wipe("d").unwrap();
    let rebuild = fresh.anti_entropy_all();

    let by_depth: Vec<Value> = [2u32, 4, 6, 8]
        .iter()
        .map(|&d| {
            let (mut c, _) = diverged(d);
            let r = c.anti_entropy("a", "c").unwrap();
            json!({"depth": d, "leaves": 1u64 << d, "shared_keys": r.shared_keys, "hashes_compared": r.hashes_compared,
                   "differing_leaves": r.differing_leaves, "keys_in_differing_leaves": r.keys_in_differing_leaves,
                   "repaired": r.repaired_keys.len()})
        })
        .collect();

    json!({
        "keys": 1000, "updates": 40, "updates_missed_by_c": missed, "merkle_depth": 6,
        "first_sweep": {"pairs": sweep.iter().map(sync_json).collect::<Vec<_>>(),
                        "shared_keys": total(&sweep, |r| r.shared_keys),
                        "hashes_compared": total(&sweep, |r| r.hashes_compared),
                        "keys_in_differing_leaves": total(&sweep, |r| r.keys_in_differing_leaves),
                        "distinct_keys_repaired": repaired_keys.len()},
        "second_sweep": {"pairs": second.len(), "hashes_compared": total(&second, |r| r.hashes_compared),
                         "repaired": total(&second, |r| r.repaired_keys.len())},
        "wiped_node": {"node": "d", "keys_before": held, "keys_after_sweep": fresh.node("d").unwrap().len(),
                       "keys_sent": total(&rebuild, |r| if r.a == "d" || r.b == "d" { r.repaired_keys.len() } else { 0 })},
        "leaf_count_trade_off_a_vs_c": by_depth,
    })
}

fn version(value: &str, n: u64) -> Versioned {
    Versioned::new(value, VClock::from_entries(&[("a", n)]))
}

fn values(e: &Engine, key: &str) -> Vec<Option<String>> {
    e.get(key)
        .unwrap_or_default()
        .into_iter()
        .map(|v| v.value)
        .collect()
}

/// One node's storage engine: crash recovery from the WAL (fsync every
/// write, group commit, a torn last record, a flipped bit), and tombstones
/// kept until the grace period ends.
pub fn storage_engine() -> Value {
    // A memtable that never fills, so everything lives in the WAL.
    let roomy = EngineConfig {
        memtable_bytes: 1 << 20,
        ..EngineConfig::default()
    };
    let five = |cfg: &EngineConfig| {
        let mut e = Engine::new(cfg.clone());
        for i in 1..=5 {
            e.put(&format!("k{i}"), vec![version(&format!("v{i}"), i)]);
        }
        e
    };
    let survivors = |e: &Engine| {
        (1..=5)
            .filter(|i| e.get(&format!("k{i}")).is_some())
            .count()
    };
    let damage = |r: &kvstore::engine::Recovery| r.damage.map(|d| d.name());

    let mut every = five(&roomy);
    let wal_bytes = every.wal_bytes();
    every.crash(0);
    let in_memory_after_crash = survivors(&every);
    let r = every.recover();
    let fsync_every_write = json!({"wal_sync_every": 1, "writes": 5, "wal_bytes": wal_bytes,
        "keys_readable_after_crash_before_replay": in_memory_after_crash,
        "replayed": r.replayed, "dropped_bytes": r.dropped_bytes, "damage": damage(&r),
        "keys_readable_after_recovery": survivors(&every)});

    let grouped_cfg = EngineConfig {
        wal_sync_every: 4,
        ..roomy.clone()
    };
    let mut grouped = five(&grouped_cfg);
    let syncs = grouped.stats();
    grouped.crash(0);
    let r = grouped.recover();
    let group_commit = json!({"wal_sync_every": 4, "writes": 5, "replayed": r.replayed,
        "keys_readable_after_recovery": survivors(&grouped), "acknowledged_but_lost": 5 - survivors(&grouped),
        "wal_bytes_written": syncs.wal_bytes});

    let mut torn = five(&roomy);
    torn.crash_during_put("k6", vec![version("v6", 6)], 10);
    let r = torn.recover();
    let torn_json = json!({"crash": "during the 6th append, 10 bytes of its record reached the disk",
        "replayed": r.replayed, "dropped_bytes": r.dropped_bytes, "damage": damage(&r),
        "keys_readable_after_recovery": survivors(&torn), "k6": values(&torn, "k6")});
    // The engine still works after the cut: the next write lands after k5.
    torn.put("k6", vec![version("v6", 6)]);
    torn.crash(0);
    let again = torn.recover();

    let mut flipped = five(&roomy);
    let last = flipped.wal_bytes() - 3;
    flipped.wal_mut().flip_bit(last);
    flipped.crash(0);
    let r = flipped.recover();
    let flipped_json = json!({"flipped_byte": last, "replayed": r.replayed, "dropped_bytes": r.dropped_bytes,
        "damage": damage(&r), "keys_readable_after_recovery": survivors(&flipped)});

    // Tombstones: a 1,000 ms grace period.
    let cfg = EngineConfig {
        memtable_bytes: 1 << 20,
        gc_grace_ms: 1_000,
        ..EngineConfig::default()
    };
    let mut e = Engine::new(cfg);
    e.put("cart:9", vec![version("socks", 1)]);
    e.flush();
    e.set_now(100);
    e.put(
        "cart:9",
        vec![Versioned::tombstone(VClock::from_entries(&[("a", 2)]))],
    );
    e.flush();
    let tables_before = e.table_count();
    e.set_now(600);
    e.major_compact();
    let within_grace = json!({"now_ms": 600, "entries_for_key": e.scan().contains_key("cart:9"),
        "tombstones_purged": e.stats().tombstones_purged, "read": values(&e, "cart:9")});
    e.set_now(1_200);
    e.major_compact();
    let after_grace = json!({"now_ms": 1_200, "entries_for_key": e.scan().contains_key("cart:9"),
        "tombstones_purged": e.stats().tombstones_purged, "read": values(&e, "cart:9")});

    json!({
        "crash_recovery": {
            "fsync_every_write": fsync_every_write,
            "group_commit": group_commit,
            "torn_last_record": torn_json,
            "write_after_torn_recovery": {"replayed": again.replayed, "damage": damage(&again)},
            "flipped_bit_in_last_record": flipped_json,
        },
        "tombstone_grace": {"gc_grace_ms": 1_000, "deleted_at_ms": 100, "tables_before_compaction": tables_before,
                            "within_grace": within_grace, "after_grace": after_grace},
    })
}

/// Per-request consistency levels: which (R, W) pairs can read a value
/// older than an acknowledged write, and what ALL costs when a replica is
/// down.
pub fn consistency() -> Value {
    let key = "user:42";
    let levels = [Consistency::One, Consistency::Quorum, Consistency::All];
    let mut grid = Vec::new();
    for &w in &levels {
        for &r in &levels {
            let mut c = cluster(Config {
                read_repair: false,
                ..Config::default()
            });
            let prefs = c.preference_list(key);
            let v1 = c
                .put_at(key, "v1", &VClock::new(), Consistency::All)
                .unwrap();
            // v2 is acknowledged by W replicas. The others have not got
            // their copy yet (in flight). Worst case for the reader: the
            // copies that landed are on the replicas it asks last.
            let p = c
                .prepare_write(&prefs[0], key, Some("v2"), &v1.clock)
                .unwrap();
            let wn = w.replicas(3);
            for t in p.targets.iter().rev().take(wn) {
                c.deliver(key, t, &p.version);
            }
            let read = c.get_at(key, r).unwrap();
            let rn = r.replicas(3);
            grid.push(json!({"write": w.name(), "read": r.name(), "w": wn, "r": rn, "r_plus_w_gt_n": rn + wn > 3,
                             "write_landed_on": p.targets.iter().rev().take(wn).map(|t| t.node.clone()).collect::<Vec<_>>(),
                             "read_asked": read.answered_by, "read_values": read.values(),
                             "stale": !read.values().contains(&"v2")}));
        }
    }

    // One replica of the key is down.
    let mut c = cluster(Config::default());
    let prefs = c.preference_list(key);
    c.put_at(key, "v1", &VClock::new(), Consistency::All)
        .unwrap();
    c.fail(&prefs[1]).unwrap();
    let outcome = |r: Result<String, kvstore::cluster::KvError>| match r {
        Ok(s) => json!({"ok": true, "detail": s}),
        Err(e) => json!({"ok": false, "detail": e.to_string()}),
    };
    let mut one_down = Vec::new();
    for &l in &levels {
        let ctx = c.get_at(key, Consistency::One).unwrap().context;
        let w = c.put_at(key, "v2", &ctx, l).map(|w| {
            format!(
                "{} acks ({} home, {} hinted)",
                w.acks,
                w.written.len(),
                w.hinted.len()
            )
        });
        let r = c
            .get_at(key, l)
            .map(|r| format!("{} replies", r.answered_by.len()));
        one_down.push(json!({"level": l.name(), "write": outcome(w), "read": outcome(r)}));
    }
    json!({"key": key, "n": 3, "preference_list": prefs, "stale_read_grid": grid,
           "one_replica_down": {"down": prefs[1], "results": one_down}})
}

fn run_json(r: &DetectorRun) -> Value {
    json!({"detector": r.name, "false_suspicions": r.false_suspicions,
           "false_suspicion_ms": r.false_suspicion_ms, "detection_ms": r.detection_ms})
}

/// The heartbeat trace of the failure-detector comparison: a beat every
/// 100 ms with 0 to 30 ms of delay, a 600 ms pause (a GC stall) at 2 s, a
/// congested network from 4 s to 7 s (every other beat lost), a crash at
/// 9 s.
pub fn heartbeat_trace() -> (Vec<u64>, u64, u64) {
    let mut rng = SplitMix64::new(11);
    let mut beats = Vec::new();
    for i in 0..90u64 {
        let sent = i * 100;
        let delay = rng.below(31);
        if (2_000..2_600).contains(&sent) || ((4_000..7_000).contains(&sent) && i % 2 == 1) {
            continue;
        }
        beats.push(sent + delay);
    }
    beats.sort_unstable();
    (beats, 9_000, 12_000)
}

/// Timeout detectors against phi accrual on one trace, and what the
/// detector's verdict does to writes (lost copies until it suspects,
/// hints after).
pub fn failure_detector() -> Value {
    let (beats, crash_ms, end_ms) = heartbeat_trace();
    let mut detectors: Vec<Box<dyn Detector>> = vec![
        Box::new(TimeoutDetector::new(300)),
        Box::new(TimeoutDetector::new(1_000)),
        Box::new(PhiAccrual::new(5.0, 1_000, 100)),
        Box::new(PhiAccrual::cassandra(100)),
    ];
    let runs: Vec<Value> = detectors
        .iter_mut()
        .map(|d| run_json(&evaluate(d.as_mut(), &beats, crash_ms, end_ms)))
        .collect();
    let mut phi = PhiAccrual::cassandra(100);
    let mut phi_timeline = Vec::new();
    let mut next = 0;
    for t in (0..=end_ms).step_by(100) {
        while next < beats.len() && beats[next] <= t {
            phi.heartbeat(beats[next]);
            next += 1;
        }
        phi_timeline.push(json!([t, (phi.phi(t) * 100.0).round() / 100.0]));
    }

    // The coordinator routes by the detector's verdict, not the truth.
    let mut c = cluster(Config::default());
    c.use_failure_detector(true);
    let on_c: Vec<String> = keys(200)
        .into_iter()
        .filter(|k| c.preference_list(k).contains(&"c".to_string()))
        .take(20)
        .collect();
    c.fail("c").unwrap();
    let mut before = json!({});
    let mut after = json!({});
    for (phase, out) in [("before", &mut before), ("after", &mut after)] {
        if phase == "after" {
            c.set_suspected("c", true).unwrap();
        }
        let (mut ok, mut lost, mut hinted) = (0, 0, 0);
        for k in &on_c[if phase == "before" { 0..10 } else { 10..20 }] {
            if let Ok(w) = c.put(k, phase, &VClock::new()) {
                ok += 1;
                hinted += w.hinted.len();
                lost += w.missed.len();
            }
        }
        *out =
            json!({"writes": 10, "acknowledged": ok, "copies_lost": lost, "copies_hinted": hinted});
    }
    c.recover("c").unwrap();
    let handoff_while_suspected = c.handoff().len();
    c.set_suspected("c", false).unwrap();
    let delivered = c.handoff().len();
    let missing_before_sweep = on_c
        .iter()
        .filter(|k| c.node("c").unwrap().versions(k).is_empty())
        .count();
    let sweep: usize = c
        .anti_entropy_all()
        .iter()
        .map(|r| r.repaired_keys.len())
        .sum();
    let missing_after_sweep = on_c
        .iter()
        .filter(|k| c.node("c").unwrap().versions(k).is_empty())
        .count();
    json!({
        "trace": {"heartbeat_ms": 100, "beats": beats.len(), "pause_ms": [2_000, 2_600],
                  "congested_ms": [4_000, 7_000], "crash_ms": crash_ms, "end_ms": end_ms},
        "detectors": runs,
        "phi_8_silence_to_suspect_ms": PhiAccrual::cassandra(100).silence_to_suspect_ms().round(),
        "phi_timeline": phi_timeline,
        "routing": {"node": "c", "writes_before_suspicion": before, "writes_after_suspicion": after,
                    "handoff_while_still_suspected": handoff_while_suspected,
                    "hints_delivered_after_trusted_again": delivered,
                    "keys_missing_on_c_before_anti_entropy": missing_before_sweep,
                    "anti_entropy_repaired": sweep,
                    "keys_missing_on_c_after_anti_entropy": missing_after_sweep},
    })
}

/// Requests per node when every request touches the key's 3 replicas.
fn load_share(ring: &Ring, keys: &[String]) -> Value {
    let mut per: BTreeMap<String, u64> = ring.nodes().iter().map(|n| (n.to_string(), 0)).collect();
    for k in keys {
        for n in ring.preference_list(k, 3) {
            *per.entry(n).or_default() += 1;
        }
    }
    let busiest = *per.values().max().unwrap();
    let mean = per.values().sum::<u64>() / per.len() as u64;
    json!({"per_node": per, "busiest_pct_of_requests": busiest * 100 / keys.len() as u64,
           "busiest_over_mean_pct": busiest * 100 / mean})
}

/// Membership changes (a node joins, a node leaves) and hot keys.
pub fn rebalance() -> Value {
    let mut c = cluster(Config::default());
    let all = keys(1_000);
    for k in &all {
        c.put(k, "v1", &VClock::new()).unwrap();
    }
    let report = |r: &kvstore::cluster::RebalanceReport| {
        json!({"node": r.node, "keys_streamed": r.keys_streamed, "keys_dropped": r.keys_dropped,
               "before": r.before, "after": r.after})
    };
    let readable = |c: &mut Cluster| {
        all.iter()
            .filter(|k| c.get(k).map(|r| r.values() == ["v1"]).unwrap_or(false))
            .count()
    };
    let copies = |c: &Cluster| c.nodes().map(|n| n.len()).sum::<usize>();
    let join = c.add_node("f").unwrap();
    let after_join = json!({"readable": readable(&mut c), "copies": copies(&c)});
    let leave = c.remove_node("b").unwrap();
    let after_leave = json!({"readable": readable(&mut c), "copies": copies(&c)});

    // Hot keys: 100,000 requests over 1,000 Zipf keys.
    let ring = Ring::with_nodes(64, &NODES);
    let names: Vec<String> = (0..30).map(|i| format!("n{i:02}")).collect();
    let big = Ring::with_nodes(64, &names.iter().map(String::as_str).collect::<Vec<_>>());
    let busiest_over_mean =
        |r: &Ring, ks: &[String]| load_share(r, ks)["busiest_over_mean_pct"].clone();
    let zipf = Zipf::new(1_000);
    let mut rng = SplitMix64::new(5);
    let requests: Vec<String> = (0..100_000)
        .map(|_| format!("key-{:04}", zipf.sample(&mut rng)))
        .collect();
    let hottest = requests.iter().filter(|k| *k == "key-0000").count();
    let uniform: Vec<String> = (0..100_000)
        .map(|_| format!("key-{:04}", rng.below(1_000)))
        .collect();
    // Mitigation: split each of the 10 hottest keys into 16 sub-keys
    // ("key-0000#0" .. "#15"); a request picks one (a read of a counter
    // would sum them, a cache would hold 16 copies).
    let split: Vec<String> = requests
        .iter()
        .map(|k| {
            let rank: usize = k[4..].parse().unwrap();
            if rank < 10 {
                format!("{k}#{}", rng.below(16))
            } else {
                k.clone()
            }
        })
        .collect();
    json!({
        "keys": 1_000,
        "add_node": report(&join), "after_add": after_join,
        "remove_node": report(&leave), "after_remove": after_leave,
        "hot_keys": {
            "requests": 100_000, "zipf_keys": 1_000,
            "hottest_key_share_pct": hottest as f64 / 1_000.0,
            "hottest_key_replicas": ring.preference_list("key-0000", 3),
            "uniform": load_share(&ring, &uniform),
            "zipf": load_share(&ring, &requests),
            "zipf_top_10_split_16_ways": load_share(&ring, &split),
            "thirty_nodes": {"zipf": busiest_over_mean(&big, &requests),
                             "zipf_top_10_split_16_ways": busiest_over_mean(&big, &split)},
        },
    })
}

fn sim_json(r: &SimReport) -> Value {
    json!({"name": r.name, "r": r.r, "w": r.w, "requests": r.requests, "reads": r.reads, "writes": r.writes,
           "ok_reads": r.ok_reads, "ok_writes": r.ok_writes, "failed": r.failed, "unavailable": r.unavailable,
           "retries": r.retries, "ok_per_s": r.ok_per_s, "error_pct": (r.error_rate() * 10_000.0).round() / 100.0,
           "stale_reads": r.stale_reads, "stale_pct": (r.stale_rate() * 10_000.0).round() / 100.0,
           "read_p50_us": r.read_p50_us, "read_p95_us": r.read_p95_us, "read_p99_us": r.read_p99_us,
           "write_p50_us": r.write_p50_us, "write_p95_us": r.write_p95_us, "write_p99_us": r.write_p99_us,
           "lost_copies": r.lost_copies, "hints_stored": r.hints_stored, "hints_delivered": r.hints_delivered,
           "detection_ms": r.detection_ms, "rejoin_ms": r.rejoin_ms, "false_suspicions": r.false_suspicions,
           "wal_replayed": r.wal_replayed, "replica_ops_per_s": r.replica_ops_per_s,
           "busiest_node_pct": r.busiest_node_pct, "read_repairs": r.read_repairs,
           "divergent_keys": r.divergent_keys, "anti_entropy_repaired": r.anti_entropy_repaired,
           "converged": r.converged, "write_amp_x100": r.write_amp_x100})
}

fn storage_json(r: &StorageReport) -> Value {
    json!({"name": r.name, "user_bytes": r.user_bytes, "disk_bytes_written": r.disk_bytes_written,
           "write_amp_x100": r.write_amp_x100, "table_write_amp_x100": r.table_write_amp_x100,
           "read_amp_x100": r.read_amp_x100, "tables_checked_x100": r.tables_checked_x100,
           "space_amp_x100": r.space_amp_x100, "compactions": r.compactions,
           "tombstones_purged": r.tombstones_purged, "tables_per_level": r.tables_per_level,
           "table_bytes": r.table_bytes, "live_bytes": r.live_bytes})
}

/// What `make load-test` prints, minus the real HTTP run: the virtual-clock
/// cluster simulation for each R/W setting and the storage-engine
/// benchmark for each compaction style.
pub fn load_test() -> Value {
    let configs = standard_configs();
    let c0 = &configs[0];
    let o = c0
        .outage
        .as_ref()
        .expect("the standard configs crash a node");
    json!({
        "workload": {"duration_ms": c0.workload.duration_ms, "ops_per_s": c0.workload.ops_per_s,
                     "read_pct": c0.workload.read_pct, "keys": c0.workload.keys, "seed": c0.workload.seed,
                     "outage": {"node": o.node, "crash_ms": o.crash_ms, "recover_ms": o.recover_ms},
                     "timeout_ms": c0.timeout_ms, "retries": c0.retries, "heartbeat_ms": c0.heartbeat_ms,
                     "phi_threshold": c0.phi_threshold, "slow_node": c0.network.slow_node},
        "simulation": configs.iter().map(|c| sim_json(&simulate(c))).collect::<Vec<_>>(),
        "storage": standard_storage_benches().iter().map(|b| storage_json(&storage_bench(b))).collect::<Vec<_>>(),
    })
}
