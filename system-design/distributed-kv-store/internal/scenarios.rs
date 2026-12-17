//! The deterministic scripts behind the regression golden files.
//!
//! `cmd/golden` (`make golden`) writes their output to
//! `tests/regression/golden/`, and the regression suite runs them again and
//! compares. Both include this one file (`#[path = ...] mod scenarios;`), so
//! the generator and the tests can never drift apart.
//!
//! Author: Animesh Kumar Dubey

use kvstore::cluster::{Cluster, Config, ReadReport, SyncReport, WriteReport};
use kvstore::hash::hash_str;
use kvstore::ring::Ring;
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
