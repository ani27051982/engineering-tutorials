//! The deterministic scripts behind the regression golden files (the
//! lesson's worked examples).
//!
//! `cmd/golden` (`make golden`) writes their output to
//! `tests/regression/golden/`, `cmd/scenarios` prints it, and the regression
//! suite runs them again and compares. All three include this one file
//! (`#[path = ...] mod scenarios;`), so they can never drift apart.
//!
//! Author: Animesh Kumar Dubey

#![allow(dead_code)]

use partitioning_rebalancing::cluster::{
    node_name, placements, Advance, Cluster, ClusterConfig, NodeId, Op, Reply,
};
use partitioning_rebalancing::crossop::{hash_scan_partitions, torn_transfer, txn_costs};
use partitioning_rebalancing::hotkey::{split_hot_key, SpaceSaving};
use partitioning_rebalancing::index::{
    any_slow, scatter_gather_latency, GlobalIndexStore, LocalIndexStore,
};
use partitioning_rebalancing::planner::{
    Action, HotSpotPolicy, RebalanceConfig, Rebalancer, Strategy,
};
use partitioning_rebalancing::range::{RangeEvent, RangeTable};
use partitioning_rebalancing::rng::{round_to, SplitMix64};
use partitioning_rebalancing::schemes::{compare, workload_keys, FixedPartitions};
use partitioning_rebalancing::sim::{run_standard, SimReport};
use serde_json::{json, Value};

/// Every golden file: (name without .json, content).
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("schemes", schemes()),
        ("range_splits", range_splits()),
        ("online_move", online_move()),
        ("triggers", triggers()),
        ("indexes_and_cross_partition", indexes_and_cross_partition()),
        ("hot_key", hot_key()),
        ("loadtest", loadtest()),
    ]
}

fn r3(x: f64) -> f64 {
    round_to(x, 3)
}

/// A reply as one line, the way a client would log it.
pub fn reply_str(r: &Reply) -> String {
    match r {
        Reply::Found(Some(e)) => format!("200 FOUND {:?} (version {})", e.value, e.version),
        Reply::Found(None) => "404 NOT FOUND".into(),
        Reply::Written { version } => format!("200 OK (version {version})"),
        Reply::Moved { leader, epoch, .. } => format!(
            "421 MOVED (leader {}, epoch {epoch})",
            leader.map_or("none".to_string(), node_name)
        ),
        Reply::TryAgain { reason, .. } => format!("503 TRY_AGAIN ({reason})"),
        Reply::Unavailable { reason } => format!("503 UNAVAILABLE ({reason})"),
    }
}

fn put(value: &str) -> Op {
    Op::Put {
        value: value.into(),
        size: 100,
    }
}

/// A cluster on `nodes` with `keys` keys of 100 bytes written through the
/// leaders (`key-0` ...).
pub fn filled(cfg: ClusterConfig, nodes: &[NodeId], keys: usize) -> Cluster {
    let mut c = Cluster::new(cfg, nodes).expect("valid config");
    for i in 0..keys {
        let k = format!("key-{i}");
        let p = c.partition_of(&k);
        let r = c.table().routes[p as usize].clone();
        c.handle(r.leader().unwrap(), &k, r.epoch, put("v"));
    }
    c
}

/// Example 1: where keys live. 100,000 keys on 4 nodes, then node 4 added,
/// then node 2 removed, under eight placement schemes.
pub fn schemes() -> Value {
    let keys = workload_keys(100_000);
    let rows: Vec<Value> = compare(&keys)
        .into_iter()
        .map(|r| {
            json!({
                "scheme": r.scheme,
                "moved_on_add_pct": r3(r.moved_on_add_pct),
                "moved_on_remove_pct": r3(r.moved_on_remove_pct),
                "skew_max_over_mean": r3(r.skew_max_over_mean),
                "lookup_ops": r3(r.lookup_ops),
                "metadata_entries": r.metadata_entries,
            })
        })
        .collect();
    // Fixed partitions: only whole partitions move, only onto the new node.
    let mut f = FixedPartitions::new(256, &[0, 1, 2, 3]);
    let before = f.counts();
    let moved = f.add_node(4);
    let after = f.counts();
    json!({
        "keys": keys.len(),
        "nodes_before": 4,
        "node_added": 4,
        "node_removed": 2,
        "ideal_moved_on_add_pct": 20.0,
        "ideal_moved_on_remove_pct": 20.0,
        "rows": rows,
        "fixed_partitions_add_node": {
            "partitions": 256,
            "per_node_before": before,
            "per_node_after": after,
            "partitions_moved": moved.len(),
            "first_moved": moved.iter().take(8).collect::<Vec<_>>(),
        },
    })
}

fn event_json(e: &RangeEvent) -> Value {
    match e {
        RangeEvent::SizeSplit { range, at } => {
            json!({"event": "size split", "range": range, "at": at})
        }
        RangeEvent::LoadSplit {
            range,
            at,
            loads,
            to,
        } => json!({
            "event": "load split", "range": range, "at": at,
            "load_below": loads.0, "load_above": loads.1, "upper_half_to_node": to,
        }),
        RangeEvent::HotKey {
            range,
            key,
            share_pct,
        } => {
            json!({"event": "hot key", "range": range, "key": key, "share_pct": share_pct})
        }
        RangeEvent::Merge {
            into,
            from,
            keys_moved,
        } => {
            json!({"event": "merge", "into": into, "from": from, "keys_moved": keys_moved})
        }
    }
}

fn ukey(i: usize) -> String {
    format!("user:{i:06}")
}

/// Example 2: range partitions split by size and by load, report a hot key
/// they cannot split, merge when cold, and move whole ranges.
pub fn range_splits() -> Value {
    // Size splits, keys arriving in order versus in random order.
    let mut seq = RangeTable::new(0, 2_500, u64::MAX);
    let mut to_last = 0;
    for i in 0..10_000 {
        let k = ukey(i);
        if seq.find(&k).0 == seq.ranges().len() - 1 {
            to_last += 1;
        }
        seq.insert(&k);
    }
    let mut order: Vec<usize> = (0..10_000).collect();
    let mut rng = SplitMix64::new(11);
    for i in (1..order.len()).rev() {
        let j = rng.below(i as u64 + 1) as usize;
        order.swap(i, j);
    }
    let mut rnd = RangeTable::new(0, 2_500, u64::MAX);
    let mut rnd_last = 0;
    for &i in &order {
        let k = ukey(i);
        if rnd.find(&k).0 == rnd.ranges().len() - 1 {
            rnd_last += 1;
        }
        rnd.insert(&k);
    }
    let sizes = |t: &RangeTable| t.ranges().iter().map(|r| r.keys.len()).collect::<Vec<_>>();

    // Load split: keys 0..9 of 1,000 take 1,200 requests in one window.
    let mut hot = RangeTable::new(0, 10_000, 1_000);
    for i in 0..1_000 {
        hot.insert(&ukey(i));
    }
    for r in 0..1_200 {
        hot.record(&ukey(r % 10));
    }
    let loads_before = hot.node_loads(&[0, 1]);
    let ev = hot.end_window(&[0, 1]);
    let loads_after = hot.node_loads(&[0, 1]);

    // One key with two thirds of a range's load: reported, not split.
    let mut one = RangeTable::new(0, 10_000, 100);
    for i in 0..100 {
        one.insert(&ukey(i));
    }
    for r in 0..300 {
        one.record(&ukey(if r % 3 == 0 { r % 50 } else { 7 }));
    }
    let one_ev = one.end_window(&[0, 1]);

    // Merge: 400 keys in ranges of at most 100, then 95% deleted.
    let mut m = RangeTable::new(0, 100, 1_000);
    for i in 0..400 {
        m.insert(&ukey(i));
    }
    let ranges_before_merge = m.ranges().len();
    for i in 0..400 {
        if i % 20 != 0 {
            m.remove(&ukey(i));
        }
    }
    let merges = m.merge_cold();

    // Whole ranges move when a node joins and when one leaves.
    let mut t = RangeTable::new(0, 100, u64::MAX);
    for i in 0..4_000 {
        t.insert(&ukey(i));
    }
    t.assign_round_robin(&[0, 1, 2, 3]);
    let before = t.node_keys(&[0, 1, 2, 3, 4]);
    let moved_add = t.add_node(4);
    let after_add = t.node_keys(&[0, 1, 2, 3, 4]);
    let moved_remove = t.remove_node(2);
    let after_remove = t.node_keys(&[0, 1, 2, 3, 4]);

    json!({
        "size_splits": {
            "max_keys": 2_500,
            "keys": 10_000,
            "sequential": {
                "ranges": seq.ranges().len(),
                "keys_per_range": sizes(&seq),
                "inserts_into_last_range_pct": r3(100.0 * to_last as f64 / 10_000.0),
            },
            "random_order": {
                "ranges": rnd.ranges().len(),
                "keys_per_range": sizes(&rnd),
                "inserts_into_last_range_pct": r3(100.0 * rnd_last as f64 / 10_000.0),
            },
        },
        "load_split": {
            "max_load_per_window": 1_000,
            "requests": 1_200,
            "hot_keys": [ukey(0), ukey(9)],
            "node_loads_before": loads_before,
            "events": ev.iter().map(event_json).collect::<Vec<_>>(),
            "node_loads_after": loads_after,
        },
        "single_hot_key": {
            "events": one_ev.iter().map(event_json).collect::<Vec<_>>(),
            "ranges_after": one.ranges().len(),
        },
        "merge": {
            "ranges_before": ranges_before_merge,
            "keys_left": m.ranges().iter().map(|r| r.keys.len()).sum::<usize>(),
            "merges": merges.len(),
            "ranges_after": m.ranges().len(),
        },
        "node_changes": {
            "keys": 4_000,
            "ranges": t.ranges().len(),
            "keys_per_node_before": before,
            "node_4_added_keys_moved": moved_add,
            "keys_per_node_after_add": after_add,
            "node_2_removed_keys_moved": moved_remove,
            "keys_per_node_after_remove": after_remove,
        },
    })
}

fn step(log: &mut Vec<Value>, c: &Cluster, who: &str, action: String, reply: &Reply) {
    log.push(json!({"t_ms": c.now_ms(), "who": who, "action": action, "reply": reply_str(reply)}));
}

/// The online move of one partition, fenced or not, with the requests a
/// client sends around it. Returns the JSON and whether the stale write
/// was lost.
pub fn move_story(fenced: bool) -> (Value, bool) {
    let cfg = ClusterConfig {
        partitions: 8,
        fenced,
        ..ClusterConfig::default()
    };
    let mut c = filled(cfg, &[1, 2, 3, 4], 0);
    for i in 0..40 {
        let k = format!("order:{i:03}");
        let p = c.partition_of(&k);
        let r = c.table().routes[p as usize].clone();
        c.handle(r.leader().unwrap(), &k, r.epoch, put("v1"));
    }
    c.trace = Some(Vec::new());
    let key = "order:007";
    let p = c.partition_of(key);
    let old = c.table().routes[p as usize].clone();
    let from = old.leader().unwrap();
    let to = (1..=4).find(|n| !old.replicas.contains(n)).unwrap();
    let mut log = Vec::new();
    c.set_now(1_000);
    let id = c.start_migration(p, Some(from), to, "node added").unwrap();
    // The first chunk of the snapshot (two entries).
    c.set_now(1_010);
    c.advance(id, 200);
    // A write during the copy goes to the migration log.
    let r = c.handle(from, key, old.epoch, put("v2"));
    step(
        &mut log,
        &c,
        "client A (table epoch current)",
        format!("PUT {key} = v2 at {}", node_name(from)),
        &r,
    );
    let mut t = 1_010;
    loop {
        t += 10;
        c.set_now(t);
        if let Advance::ReadyToFlip(_) = c.advance(id, 200) {
            break;
        }
    }
    let r = c.handle(from, key, old.epoch, put("v3"));
    step(
        &mut log,
        &c,
        "client A",
        format!("PUT {key} = v3 at {}", node_name(from)),
        &r,
    );
    let r = c.handle(from, key, old.epoch, Op::Get);
    step(
        &mut log,
        &c,
        "client A",
        format!("GET {key} at {}", node_name(from)),
        &r,
    );
    c.set_now(t + 2);
    c.flip(id).unwrap();
    let new = c.table().routes[p as usize].clone();
    // Client B still has the old routing table.
    let r = c.handle(from, key, old.epoch, put("v4"));
    let stale_acked = matches!(r, Reply::Written { .. });
    step(
        &mut log,
        &c,
        "client B (old table)",
        format!("PUT {key} = v4 at {}", node_name(from)),
        &r,
    );
    if let Reply::Moved {
        leader: Some(l),
        epoch,
        ..
    } = r
    {
        let r = c.handle(l, key, epoch, put("v4"));
        step(
            &mut log,
            &c,
            "client B (after MOVED)",
            format!("PUT {key} = v4 at {}", node_name(l)),
            &r,
        );
    }
    let read = c
        .read_authoritative(key)
        .map(|e| e.value)
        .unwrap_or_default();
    // Later every node refreshes its view from the routing table.
    c.set_now(t + 5_000);
    c.refresh_all_nodes();
    let after = c
        .read_authoritative(key)
        .map(|e| e.value)
        .unwrap_or_default();
    let lost = stale_acked && after != "v4";
    let m = &c.migrations()[&id];
    let v = json!({
        "fenced": fenced,
        "key": key,
        "partition": p,
        "before": {"replicas": old.replicas.iter().map(|&n| node_name(n)).collect::<Vec<_>>(), "epoch": old.epoch},
        "after": {"replicas": new.replicas.iter().map(|&n| node_name(n)).collect::<Vec<_>>(), "epoch": new.epoch},
        "migration": {
            "keys_copied": m.keys_copied,
            "bytes_copied": m.bytes_copied,
            "log_entries_replayed": m.log_entries,
            "write_freeze_ms": if fenced { m.finished_ms.unwrap_or(0) - m.frozen_at_ms.unwrap_or(0) } else { 0 },
        },
        "requests": log,
        "value_on_the_leader_after_flip": read,
        "value_after_every_node_refreshed": after,
        "acknowledged_write_lost": lost,
        "trace": c.trace.clone().unwrap_or_default(),
    });
    (v, lost)
}

/// Example 3: moving partition 3 from n4 to n1 while a client writes:
/// snapshot copy, log catch-up, a short freeze, the fenced flip with a new
/// epoch and `MOVED` for a stale client; then the same move unfenced, where
/// the old owner acknowledges a write that is lost.
pub fn online_move() -> Value {
    let (fenced, _) = move_story(true);
    let (unfenced, _) = move_story(false);
    json!({"fenced": fenced, "unfenced_bug": unfenced})
}

/// Apply one planner action to a cluster at once (no traffic, no pacing).
pub fn apply(c: &mut Cluster, a: &Action) {
    match a {
        Action::TransferLeader { partition, to, .. } => {
            let _ = c.transfer_leader(*partition, *to);
        }
        Action::Move {
            partition,
            from,
            to,
            reason,
        } => {
            if let Ok(id) = c.start_migration(*partition, *from, *to, reason) {
                while !matches!(c.advance(id, u64::MAX), Advance::ReadyToFlip(_)) {}
                let _ = c.flip(id);
            }
        }
    }
}

/// The hot-spot policy over `windows` windows of noisy load: 8 partitions
/// on 4 nodes, each serving 100 to 299 requests a window, drawn afresh every
/// window (no real hot spot, only noise). Returns the actions taken (one
/// string per action, with its window) and how many of them touched a
/// partition already touched in the 3 windows before (flapping).
pub fn hot_spot_windows(policy: HotSpotPolicy, windows: u64, seed: u64) -> (Vec<String>, usize) {
    let mut pol = policy;
    let mut c = Cluster::new(
        ClusterConfig {
            partitions: 8,
            ..ClusterConfig::default()
        },
        &[1, 2, 3, 4],
    )
    .unwrap();
    let mut rng = SplitMix64::new(seed);
    let mut actions = Vec::new();
    let mut last: std::collections::BTreeMap<u32, u64> = std::collections::BTreeMap::new();
    let mut flaps = 0;
    for w in 1..=windows {
        let loads: Vec<u64> = (0..8).map(|_| 100 + rng.below(200)).collect();
        let d = pol.decide(c.table(), &c.live_nodes(), &loads);
        if let Some(a) = d.action {
            let p = match &a {
                Action::Move { partition, .. } | Action::TransferLeader { partition, .. } => {
                    *partition
                }
            };
            if last.get(&p).is_some_and(|&lw| w - lw <= 3) {
                flaps += 1;
            }
            last.insert(p, w);
            actions.push(format!("window {w}: {}", a.describe()));
            apply(&mut c, &a);
        }
    }
    (actions, flaps)
}

/// Example 4: the three triggers. A node joins (fewest moves versus mod N),
/// a node fails (lease, promotion, re-replication), a node is drained, and
/// a hot spot (leadership transfer, hysteresis, a partition that cannot be
/// helped).
pub fn triggers() -> Value {
    let cfg = ClusterConfig::default();
    let keys = 2_000;

    // Node added.
    let mut join = Vec::new();
    for (name, strategy) in [
        ("fewest moves", Strategy::MinimalMoves),
        ("mod N placement", Strategy::ModN),
    ] {
        let mut c = filled(cfg.clone(), &[1, 2, 3, 4], keys);
        let before = placements(c.table());
        c.add_node(5);
        let mut rb = Rebalancer::new(RebalanceConfig {
            strategy,
            ..RebalanceConfig::default()
        });
        let planned = rb.replan(&c, "node added");
        rb.run_to_completion(&mut c);
        let moved = before.difference(&placements(c.table())).count();
        let readable = (0..keys)
            .filter(|i| c.read_authoritative(&format!("key-{i}")).is_some())
            .count();
        join.push(json!({
            "strategy": name,
            "moves_planned": planned,
            "replicas_moved": moved,
            "of_replicas": 128,
            "keys_copied": c.stats.keys_moved,
            "bytes_copied": c.stats.bytes_moved,
            "leader_transfers": c.stats.leader_transfers,
            "replicas_per_node": c.replica_counts().iter().map(|(n, v)| (node_name(*n), *v)).collect::<std::collections::BTreeMap<_, _>>(),
            "leaders_per_node": c.leader_counts().iter().map(|(n, v)| (node_name(*n), *v)).collect::<std::collections::BTreeMap<_, _>>(),
            "keys_readable": readable,
        }));
    }

    // Node failure: n2 stops heartbeating at 1,000 ms.
    let mut c = filled(cfg.clone(), &[1, 2, 3, 4], keys);
    let led_by_2 = (0..64u32)
        .find(|&p| c.table().routes[p as usize].leader() == Some(2))
        .unwrap();
    let probe = (0..keys)
        .map(|i| format!("key-{i}"))
        .find(|k| c.partition_of(k) == led_by_2)
        .unwrap();
    let epoch0 = c.table().routes[led_by_2 as usize].epoch;
    let mut timeline = Vec::new();
    c.tick(1_000);
    c.isolate(2);
    timeline.push(
        json!({"t_ms": 1_000, "event": "n2 cut off (last heartbeat; its lease runs to 3,000 ms)"}),
    );
    c.tick(2_000);
    let r = c.handle(2, &probe, epoch0, Op::Get);
    timeline.push(json!({"t_ms": 2_000, "event": format!("GET {probe} at n2 (lease still valid)"), "reply": reply_str(&r)}));
    let dead = c.tick(3_100);
    let r = c.handle(2, &probe, epoch0, Op::Get);
    timeline.push(json!({"t_ms": 3_100, "event": format!("GET {probe} at n2 (lease expired, not yet declared dead: {})", dead.is_empty()), "reply": reply_str(&r)}));
    let dead = c.tick(4_100);
    let route = c.table().routes[led_by_2 as usize].clone();
    let under = c
        .table()
        .routes
        .iter()
        .filter(|r| r.replicas.len() < 2)
        .count();
    timeline.push(json!({
        "t_ms": 4_100,
        "event": format!("declared dead: {}; partition {led_by_2} now led by {} at epoch {}", dead.iter().map(|&n| node_name(n)).collect::<Vec<_>>().join(", "), route.leader().map_or("none".into(), node_name), route.epoch),
        "promotions": c.stats.promotions,
        "under_replicated_partitions": under,
    }));
    let r = c.handle(route.leader().unwrap(), &probe, route.epoch, Op::Get);
    timeline.push(json!({"t_ms": 4_100, "event": format!("GET {probe} at the new leader"), "reply": reply_str(&r)}));
    let mut rb = Rebalancer::new(RebalanceConfig::default());
    let planned = rb.replan(&c, "node failed");
    rb.run_to_completion(&mut c);
    let failure = json!({
        "lease_ms": cfg.lease_ms,
        "failure_timeout_ms": cfg.failure_timeout_ms,
        "timeline": timeline,
        "re_replication_moves": planned,
        "bytes_copied": c.stats.bytes_moved,
        "under_replicated_after": c.table().routes.iter().filter(|r| r.replicas.len() < 2).count(),
        "keys_readable": (0..keys).filter(|i| c.read_authoritative(&format!("key-{i}")).is_some()).count(),
        "unsafe_config_rejected": Cluster::new(ClusterConfig { lease_ms: 3_000, failure_timeout_ms: 2_000, ..ClusterConfig::default() }, &[1, 2]).err(),
    });

    // Graceful removal: drain n3 of five.
    let mut c = filled(cfg.clone(), &[1, 2, 3, 4, 5], keys);
    let held = c.replica_counts()[&3];
    c.drain(3);
    let mut rb = Rebalancer::new(RebalanceConfig::default());
    let planned = rb.replan(&c, "node removed");
    rb.run_to_completion(&mut c);
    let drain = json!({
        "node": "n3",
        "replicas_before": held,
        "moves": planned,
        "replicas_after": c.nodes()[&3].replicas.len(),
        "keys_readable": (0..keys).filter(|i| c.read_authoritative(&format!("key-{i}")).is_some()).count(),
    });

    // Hot spot.
    let c = Cluster::new(
        ClusterConfig {
            partitions: 8,
            ..ClusterConfig::default()
        },
        &[1, 2, 3, 4],
    )
    .unwrap();
    let mut loads = vec![10u64; 8];
    loads[0] = 100;
    loads[4] = 100;
    let d = HotSpotPolicy::new(1.3, 0.1, 3).decide(c.table(), &c.live_nodes(), &loads);
    let mut loads1 = vec![10u64; 8];
    loads1[0] = 300;
    let d1 = HotSpotPolicy::new(1.3, 0.1, 3).decide(c.table(), &c.live_nodes(), &loads1);
    let (naive, naive_flaps) = hot_spot_windows(HotSpotPolicy::new(1.1, 0.0, 0), 30, 5);
    let (damped, damped_flaps) = hot_spot_windows(HotSpotPolicy::new(1.3, 0.1, 3), 30, 5);
    let hot = json!({
        "two_hot_partitions_on_n1": {
            "loads": loads,
            "max_over_mean": r3(d.max_over_mean),
            "action": d.action.map(|a| a.describe()),
        },
        "one_partition_with_all_the_load": {
            "loads": loads1,
            "max_over_mean": r3(d1.max_over_mean),
            "action": d1.action.map(|a| a.describe()),
            "note": d1.note,
        },
        "noise_only_30_windows": {
            "loads": "8 partitions, each 100 to 299 requests per window, drawn afresh",
            "without_hysteresis": {"threshold": 1.1, "min_gain": 0.0, "cooldown_windows": 0, "actions": naive.len(), "same_partition_again_within_3_windows": naive_flaps, "first_actions": naive.iter().take(6).collect::<Vec<_>>()},
            "with_hysteresis": {"threshold": 1.3, "min_gain": 0.1, "cooldown_windows": 3, "actions": damped.len(), "same_partition_again_within_3_windows": damped_flaps, "first_actions": damped.iter().take(6).collect::<Vec<_>>()},
        },
    });

    json!({
        "cluster": {"nodes": 4, "partitions": 64, "replication": 2, "keys": keys, "value_bytes": 100},
        "node_added": join,
        "node_failed": failure,
        "node_drained": drain,
        "hot_spot": hot,
    })
}

/// Example 5: what partitioning costs other operations: a secondary index
/// kept per partition or globally, the tail of a scatter-gather, multi-key
/// transactions and scans.
pub fn indexes_and_cross_partition() -> Value {
    let cities = [
        "oslo", "lima", "pune", "kyiv", "rome", "nice", "baku", "doha",
    ];
    let mut local = LocalIndexStore::new(16);
    let mut global = GlobalIndexStore::new(16, 50, 1);
    for i in 0..1_000 {
        let u = format!("user:{i:04}");
        local.put(&u, cities[i % 8]);
        global.put(&u, cities[i % 8], 0);
    }
    let (lw, gw) = (local.write_partitions, global.write_partitions);
    let local_hits = local.query("pune").len();
    let global_hits = global.query("pune", 100).len();
    let (lq, gq) = (local.query_partitions, global.query_partitions);
    global.put("user:0002", "rome", 1_000);
    let stale = global.query("rome", 1_010).contains("user:0002");
    let fresh = global.query("rome", 1_050).contains("user:0002");
    local.put("user:0002", "rome");
    let local_now = local.query("rome").contains("user:0002");

    let fanout: Vec<Value> = [1usize, 4, 16, 64]
        .into_iter()
        .map(|f| {
            let (p50, p95, p99) = scatter_gather_latency(f, 20_000, 1);
            json!({"partitions_asked": f, "p50_ms": r3(p50 as f64 / 1000.0), "p95_ms": r3(p95 as f64 / 1000.0), "p99_ms": r3(p99 as f64 / 1000.0), "chance_a_partition_stalls_pct": r3(100.0 * any_slow(0.01, f as u32))})
        })
        .collect();

    let txns: Vec<Value> = [2usize, 4, 8]
        .into_iter()
        .flat_map(|k| [false, true].map(|tagged| (k, tagged)))
        .map(|(k, tagged)| {
            let t = txn_costs(10_000, k, 64, tagged, 3);
            json!({
                "keys": k, "hash_tag": tagged,
                "single_partition_pct": r3(t.single_partition_pct),
                "mean_partitions": r3(t.mean_partitions),
                "mean_messages": r3(t.mean_messages),
                "mean_round_trips": r3(t.mean_round_trips),
                "fail_pct_if_each_partition_is_down_0_1_pct": r3(t.fail_pct_at_99_9),
            })
        })
        .collect();

    let mut ranges = RangeTable::new(0, 2_500, u64::MAX);
    for k in workload_keys(100_000) {
        ranges.insert(&k);
    }
    let (seen, after, why) = torn_transfer();
    json!({
        "secondary_index": {
            "partitions": 16,
            "users": 1_000,
            "local": {
                "partitions_written_per_put": r3(lw as f64 / 1_000.0),
                "partitions_asked_per_query": lq,
                "query_pune_results": local_hits,
                "sees_a_move_at_once": local_now,
            },
            "global": {
                "index_lag_ms": 50,
                "partitions_written_per_put": r3(gw as f64 / 1_000.0),
                "partitions_asked_per_query": gq,
                "query_pune_results": global_hits,
                "user_0002_in_rome_10_ms_after_the_write": stale,
                "user_0002_in_rome_50_ms_after_the_write": fresh,
            },
        },
        "scatter_gather": {
            "per_partition": "1 ms + exponential(0.5 ms); 1% stall 50 ms",
            "rows": fanout,
        },
        "transactions": {"partitions": 64, "transactions": 10_000, "rows": txns},
        "scan_100_consecutive_keys": {
            "hash_partitions_touched_of_64": hash_scan_partitions(1_000, 100, 64),
            "range_partitions_touched": ranges.ranges_for_scan(&ukey(1_000), &ukey(1_099)),
            "range_partitions_total": ranges.ranges().len(),
        },
        "transfer_across_partitions_during_a_move": {
            "balance_before": 200,
            "sum_read_mid_transfer": seen,
            "sum_after": after,
            "credit_reply": why,
        },
    })
}

/// Example 6: one celebrity key with 30% of the traffic: found by a
/// Space-Saving counter, then split into sub-keys.
pub fn hot_key() -> Value {
    let mut ss = SpaceSaving::new(64);
    let mut rng = SplitMix64::new(9);
    for _ in 0..100_000 {
        if rng.chance(0.3) {
            ss.observe("celebrity");
        } else if rng.chance(0.05) {
            ss.observe("trending");
        } else {
            ss.observe(&format!("user:{:06}", rng.below(100_000)));
        }
    }
    let hot: Vec<Value> = ss
        .hot(0.02)
        .into_iter()
        .map(|(k, c)| json!({"key": k, "at_least": c, "share_pct": r3(100.0 * c as f64 / ss.total as f64)}))
        .collect();
    let rows: Vec<Value> = [false, true]
        .into_iter()
        .flat_map(|cached| [1u32, 2, 4, 8, 16, 64].map(|parts| (parts, cached)))
        .map(|(parts, cached)| {
            let r = split_hot_key(100_000, 0.3, 8, 64, parts, cached, 7);
            json!({"parts": parts, "cached_reads": cached, "max_over_mean": r3(r.max_over_mean), "store_requests_per_request": r3(r.amplification)})
        })
        .collect();
    json!({
        "detection": {"requests": 100_000, "counter_slots": 64, "found_for_sure_above_share": r3(1.0 / 64.0), "report_above_share": 0.02, "true_shares_pct": {"celebrity": 30.0, "trending": 3.5}, "hot": hot},
        "split": {
            "requests": 100_000,
            "hot_share": 0.3,
            "nodes": 8,
            "partitions": 64,
            "hot_key": "90% increments, 10% reads; reads sum every part (or a sum cached for 100 ms)",
            "rows": rows,
        },
    })
}

fn report_json(r: &SimReport) -> Value {
    json!({
        "name": r.name,
        "requests": r.requests,
        "ok": r.ok,
        "failed": r.failed,
        "error_pct": r3(r.error_pct),
        "p50_ms": r3(r.p50_us as f64 / 1000.0),
        "p95_ms": r3(r.p95_us as f64 / 1000.0),
        "p99_ms": r3(r.p99_us as f64 / 1000.0),
        "p99_steady_ms": r3(r.p99_steady_us as f64 / 1000.0),
        "p99_during_add_ms": r3(r.p99_add_us as f64 / 1000.0),
        "p99_during_rereplication_ms": r3(r.p99_failure_us as f64 / 1000.0),
        "add_moves": r.add_moves,
        "add_mib": r3(r.add_mib),
        "add_rebalance_s": r3(r.add_rebalance_s),
        "failure_moves": r.failure_moves,
        "failure_mib": r3(r.failure_mib),
        "failure_recovery_s": r3(r.failure_recovery_s),
        "promotions": r.promotions,
        "leader_transfers": r.leader_transfers,
        "max_freeze_ms": r3(r.max_freeze_us as f64 / 1000.0),
        "redirects": r.redirects,
        "try_again": r.try_again,
        "unavailable": r.unavailable,
        "stale_reads": r.stale_reads,
        "lost_writes": r.lost_writes,
        "p99_by_second_ms": r.p99_by_second_us.iter().map(|&u| r3(u as f64 / 1000.0)).collect::<Vec<_>>(),
        "errors_by_second": r.errors_by_second,
    })
}

/// The `make load-test` simulation (the same numbers the program prints).
pub fn loadtest() -> Value {
    let (w, reports) = run_standard();
    json!({
        "workload": {
            "seed": w.seed,
            "duration_s": w.duration_ms / 1000,
            "rate_per_s": w.rate_per_s,
            "keys": w.keys,
            "value_kib": w.value_bytes / 1024,
            "write_share": w.write_share,
            "hot": format!("{}% of keys get {}% of requests", (w.hot_keys_share * 100.0).round(), (w.hot_requests_share * 100.0).round()),
            "nodes": w.nodes,
            "partitions": w.partitions,
            "replication": w.replication,
            "node_added_at_s": w.add_node_at_ms / 1000,
            "node_killed_at_s": w.kill_node_at_ms / 1000,
            "node_killed": node_name(w.kill_node),
            "clients": w.clients,
            "deadline_ms": w.deadline_ms,
            "attempts": w.max_attempts,
            "node_copy_mib_per_s": w.node_copy_bytes_per_s / (1 << 20),
        },
        "reports": reports.iter().map(report_json).collect::<Vec<_>>(),
    })
}
