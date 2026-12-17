//! Failure stories on the simulated cluster.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{replicas_agree, Seeded, NODES};
use kvstore::cluster::{Cluster, Config};
use kvstore::vclock::VClock;
use std::collections::BTreeMap;

/// A node crashes in the middle of a stream of writes. Every write still
/// succeeds (sloppy quorum), reads keep working, and after recovery the
/// hints are handed off and every key's replicas agree again.
#[test]
fn crash_during_writes_then_handoff_converges() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    let mut latest = BTreeMap::new();
    for i in 0..300 {
        let k = format!("user:{i}");
        let w = c.put(&k, &format!("v1-{i}"), &VClock::new()).unwrap();
        latest.insert(k, w.clock);
    }
    c.fail("b").unwrap();
    let mut hinted = 0;
    for i in (0..300).step_by(3) {
        let k = format!("user:{i}");
        let ctx = c.get(&k).unwrap().context;
        let w = c.put(&k, &format!("v2-{i}"), &ctx).unwrap();
        hinted += w.hinted.len();
        latest.insert(k, w.clock);
    }
    assert!(hinted > 0, "some updates were meant for b");
    let held: usize = c.nodes().map(|n| n.hints().len()).sum();
    assert_eq!(held, hinted);
    c.recover("b").unwrap();
    assert_eq!(c.handoff().len(), hinted);
    for (k, clock) in &latest {
        assert!(replicas_agree(&c, k), "{k}");
        let r = c.get(k).unwrap();
        assert_eq!(&r.context, clock);
        assert!(
            r.repaired.is_empty(),
            "handoff left nothing for read repair"
        );
    }
}

/// Seeded random workload with crashes and recoveries, hinted handoff off
/// so replicas really diverge. One anti-entropy sweep makes every replica
/// agree, and every key reads back as its last successful write.
#[test]
fn random_workload_with_crashes_converges_after_anti_entropy() {
    let cfg = Config {
        hinted_handoff: false,
        read_repair: false,
        ..Config::default()
    };
    let mut c = Cluster::new(cfg, &NODES).unwrap();
    let mut rng = Seeded::new(2026);
    let mut expected: BTreeMap<String, String> = BTreeMap::new();
    let mut failed: Option<&str> = None;
    for step in 0..2_000 {
        if step % 150 == 0 {
            // Recover the failed node (if any) and crash another.
            if let Some(n) = failed.take() {
                c.recover(n).unwrap();
            }
            let n = NODES[rng.below(5) as usize];
            c.fail(n).unwrap();
            failed = Some(n);
        }
        let k = format!("k{}", rng.below(120));
        // Read-modify-write: with one node down, R = W = 2 always succeed.
        let ctx = c.get(&k).unwrap().context;
        let v = format!("{k}@{step}");
        c.put(&k, &v, &ctx).unwrap();
        expected.insert(k, v);
    }
    if let Some(n) = failed {
        c.recover(n).unwrap();
    }
    let diverged = expected.keys().filter(|k| !replicas_agree(&c, k)).count();
    assert!(diverged > 0, "the workload should leave stale replicas");
    let repaired: usize = c
        .anti_entropy_all()
        .iter()
        .map(|r| r.repaired_keys.len())
        .sum();
    assert!(repaired >= diverged);
    for (k, v) in &expected {
        assert!(replicas_agree(&c, k), "{k}");
        assert_eq!(c.get(k).unwrap().values(), vec![v.as_str()], "{k}");
    }
}

/// Read repair alone fixes only what is read; anti-entropy fixes the rest.
#[test]
fn read_repair_fixes_hot_keys_and_anti_entropy_the_cold_ones() {
    let cfg = Config {
        hinted_handoff: false,
        ..Config::default()
    };
    let mut c = Cluster::new(cfg, &NODES).unwrap();
    let keys: Vec<String> = (0..100).map(|i| format!("k{i}")).collect();
    for k in &keys {
        c.put(k, "v1", &VClock::new()).unwrap();
    }
    c.fail("e").unwrap();
    for k in &keys {
        let ctx = c.get(k).unwrap().context;
        c.put(k, "v2", &ctx).unwrap();
    }
    c.recover("e").unwrap();
    let on_e: Vec<&String> = keys
        .iter()
        .filter(|k| c.preference_list(k).contains(&"e".to_string()))
        .collect();
    let (hot, cold) = on_e.split_at(on_e.len() / 2);
    for k in hot {
        c.get(k).unwrap();
        assert!(replicas_agree(&c, k));
    }
    assert!(
        cold.iter().all(|k| !replicas_agree(&c, k)),
        "cold keys stay stale until something repairs them"
    );
    let repaired: usize = c
        .anti_entropy_all()
        .iter()
        .map(|r| r.repaired_keys.len())
        .sum();
    assert_eq!(repaired, cold.len());
    assert!(on_e.iter().all(|k| replicas_agree(&c, k)));
}

/// Many clients update the same keys concurrently through different
/// coordinators; every conflict surfaces as siblings, and a client that
/// merges them leaves exactly one version on every replica.
#[test]
fn concurrent_updates_surface_as_siblings_and_merge_cleanly() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    for i in 0..50 {
        let k = format!("cart:{i}");
        let base = c.put(&k, "", &VClock::new()).unwrap().clock;
        let p = c.preference_list(&k);
        for (j, coord) in p.iter().enumerate() {
            c.put_via(coord, &k, &format!("item{j}"), &base).unwrap();
        }
        let r = c.get(&k).unwrap();
        assert_eq!(
            r.values(),
            vec!["item0", "item1", "item2"],
            "three concurrent writers, three siblings"
        );
        let merged = r.values().join(",");
        c.put(&k, &merged, &r.context).unwrap();
        let after = c.get(&k).unwrap();
        assert_eq!(after.values(), vec![merged.as_str()]);
        assert!(replicas_agree(&c, &k));
    }
}

/// Tunable quorums under the same failure: R = 3 makes reads fail when one
/// replica is down, R = 1 keeps them available; W = 3 with a strict quorum
/// makes writes fail.
#[test]
fn tuning_r_and_w_trades_availability_for_freshness() {
    let strict = Config {
        hinted_handoff: false,
        ..Config::default()
    };
    let mut c = Cluster::new(strict, &NODES).unwrap();
    c.put("k", "v", &VClock::new()).unwrap();
    let p = c.preference_list("k");
    c.fail(&p[0]).unwrap();
    c.set_quorum(3, 1).unwrap();
    assert!(c.get("k").is_err());
    assert!(c.put("k", "w", &VClock::new()).is_ok());
    c.set_quorum(1, 3).unwrap();
    assert!(c.get("k").is_ok());
    assert!(c.put("k", "x", &VClock::new()).is_err());
    // The same with hinted handoff: W = 3 succeeds through a stand-in.
    let mut sloppy = Cluster::new(
        Config {
            w: 3,
            ..Config::default()
        },
        &NODES,
    )
    .unwrap();
    sloppy.fail(&p[0]).unwrap();
    assert_eq!(
        sloppy.put("k", "v", &VClock::new()).unwrap().hinted.len(),
        1
    );
}

/// A tombstone survives a replica that missed the delete: anti-entropy
/// spreads the delete instead of bringing the value back.
#[test]
fn deletes_survive_a_replica_that_missed_them() {
    let cfg = Config {
        hinted_handoff: false,
        read_repair: false,
        ..Config::default()
    };
    let mut c = Cluster::new(cfg, &NODES).unwrap();
    let w = c.put("k", "secret", &VClock::new()).unwrap();
    let p = c.preference_list("k");
    c.fail(&p[2]).unwrap();
    c.delete("k", &w.clock).unwrap();
    c.recover(&p[2]).unwrap();
    assert_eq!(
        c.node(&p[2]).unwrap().versions("k")[0].value.as_deref(),
        Some("secret")
    );
    c.anti_entropy_all();
    assert!(replicas_agree(&c, "k"));
    c.set_quorum(3, 2).unwrap();
    assert!(
        !c.get("k").unwrap().found(),
        "even reading all three replicas finds no value"
    );
}
