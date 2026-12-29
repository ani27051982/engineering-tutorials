//! One test per bug that is easy to reintroduce. Each name says the bug;
//! each test fails if the bug comes back.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios::{hot_spot_windows, move_story};
use partitioning_rebalancing::cluster::{
    Advance, Cluster, ClusterConfig, Op, Phase, Reply, FINISHED_MIGRATIONS_KEPT, MAX_CATCH_UP_STEPS,
};
use partitioning_rebalancing::http::Request;
use partitioning_rebalancing::planner::{
    Action, HotSpotPolicy, RebalanceConfig, Rebalancer, Strategy,
};
use partitioning_rebalancing::range::RangeTable;
use partitioning_rebalancing::schemes::{moved_pct, workload_keys, FixedPartitions, ModN};
use partitioning_rebalancing::server::{Service, ServiceConfig};
use partitioning_rebalancing::sim::{simulate, standard_configs, Workload};

fn put(value: &str) -> Op {
    Op::Put {
        value: value.into(),
        size: 100,
    }
}

fn cluster(fenced: bool) -> Cluster {
    Cluster::new(
        ClusterConfig {
            partitions: 8,
            fenced,
            ..ClusterConfig::default()
        },
        &[1, 2, 3, 4],
    )
    .unwrap()
}

fn req(method: &str, path: &str, query: &[(&str, &str)]) -> Request {
    Request {
        method: method.into(),
        path: path.into(),
        query: query
            .iter()
            .map(|(k, v)| (k.to_string(), v.to_string()))
            .collect(),
        headers: Vec::new(),
        body: Vec::new(),
    }
}

/// The flip must tell the old owner. If it does not, a client with the old
/// routing table writes to the old owner, gets `200 OK`, and the write is
/// gone once the old owner learns it no longer holds the partition.
#[test]
fn regression_unfenced_flip_loses_acknowledged_writes() {
    let (_, lost_fenced) = move_story(true);
    let (_, lost_unfenced) = move_story(false);
    assert!(!lost_fenced, "the fenced flip must not lose a write");
    assert!(
        lost_unfenced,
        "the demonstration of the bug must still show it"
    );
}

/// After a fenced flip the old owner must answer `MOVED` to a client that
/// still sends the old epoch, and must not apply the write.
#[test]
fn regression_old_owner_accepts_write_after_flip() {
    let mut c = cluster(true);
    let p = 1;
    let r = c.table().routes[p].clone();
    let key = (0..100)
        .map(|i| format!("k{i}"))
        .find(|k| c.partition_of(k) == p as u32)
        .unwrap();
    c.handle(r.leader().unwrap(), &key, r.epoch, put("before"));
    let to = (1..=4).find(|n| !r.replicas.contains(n)).unwrap();
    let id = c.start_migration(p as u32, r.leader(), to, "test").unwrap();
    while !matches!(c.advance(id, 1 << 20), Advance::ReadyToFlip(_)) {}
    c.flip(id).unwrap();
    let reply = c.handle(r.leader().unwrap(), &key, r.epoch, put("stale"));
    assert!(
        matches!(reply, Reply::Moved { leader: Some(l), .. } if l == to),
        "{reply:?}"
    );
    assert_eq!(c.read_authoritative(&key).unwrap().value, "before");
}

/// Log replay must never put an older value over a newer one the snapshot
/// already copied (writes during the copy are both in the log and, for keys
/// copied late, in the snapshot).
#[test]
fn regression_catch_up_replay_overwrites_newer_value() {
    let mut c = cluster(true);
    let p = 2u32;
    let r = c.table().routes[p as usize].clone();
    let leader = r.leader().unwrap();
    let key = (0..100)
        .map(|i| format!("k{i}"))
        .find(|k| c.partition_of(k) == p)
        .unwrap();
    c.handle(leader, &key, r.epoch, put("v1"));
    let to = (1..=4).find(|n| !r.replicas.contains(n)).unwrap();
    let id = c.start_migration(p, Some(leader), to, "test").unwrap();
    c.handle(leader, &key, r.epoch, put("v2")); // logged
    c.handle(leader, &key, r.epoch, put("v3")); // logged; the snapshot copies v3
    while c.migrations()[&id].phase == Phase::Copying {
        c.advance(id, 1 << 20);
    }
    let copied = c.nodes()[&to].replicas[&p].data[&key].clone();
    assert_eq!(copied.value, "v3");
    // Replay one log entry at a time: the target must never go back to v2.
    while matches!(c.advance(id, 1), Advance::Progress(_)) {
        let now = &c.nodes()[&to].replicas[&p].data[&key];
        assert!(
            now.version >= copied.version,
            "replay went back to {:?}",
            now.value
        );
    }
    c.flip(id).unwrap();
    assert_eq!(c.read_authoritative(&key).unwrap().value, "v3");
}

/// `hash(key) mod N` moves about 80% of keys when a fifth node joins; fixed
/// partitions move about 20%; the fewest-moves planner moves one replica
/// in five.
#[test]
fn regression_hash_mod_n_moves_most_keys() {
    let keys = workload_keys(20_000);
    let m = moved_pct(
        &keys,
        &ModN {
            nodes: vec![0, 1, 2, 3],
        },
        &ModN {
            nodes: vec![0, 1, 2, 3, 4],
        },
    );
    assert!(m > 75.0, "{m}");
    let f4 = FixedPartitions::new(256, &[0, 1, 2, 3]);
    let mut f5 = f4.clone();
    f5.add_node(4);
    let f = moved_pct(&keys, &f4, &f5);
    assert!(f > 15.0 && f < 25.0, "{f}");
    for (strategy, most) in [(Strategy::MinimalMoves, 26), (Strategy::ModN, 128)] {
        let mut c = Cluster::new(ClusterConfig::default(), &[1, 2, 3, 4]).unwrap();
        c.add_node(5);
        let mut rb = Rebalancer::new(RebalanceConfig {
            strategy,
            ..RebalanceConfig::default()
        });
        let planned = rb.replan(&c, "node added");
        if strategy == Strategy::MinimalMoves {
            assert!(planned <= most, "{planned} moves for a 5th node");
        } else {
            assert!(planned > 60, "mod N should still show the cost: {planned}");
        }
    }
}

/// A move whose target dies must be aborted (and the partition unfrozen),
/// not left waiting forever; and no new move may target a dead node.
#[test]
fn regression_migration_to_dead_node_never_aborts() {
    let mut c = cluster(true);
    c.tick(0);
    let r = c.table().routes[0].clone();
    let to = (1..=4).find(|n| !r.replicas.contains(n)).unwrap();
    let id = c.start_migration(0, r.leader(), to, "test").unwrap();
    c.advance(id, 10);
    c.kill(to);
    c.tick(3_100);
    assert_eq!(c.migrations()[&id].phase, Phase::Aborted);
    assert!(c.start_migration(0, r.leader(), to, "again").is_err());
    let mut rb = Rebalancer::new(RebalanceConfig::default());
    rb.replan(&c, "node failed");
    rb.run_to_completion(&mut c);
    assert!(c.table().routes.iter().all(|r| !r.replicas.contains(&to)));
}

/// Between a crash and its detection (3 s) a move must not go on: a flip
/// onto a node that is already dead gives up the healthy copy for nothing.
#[test]
fn regression_move_flips_onto_a_node_that_crashed() {
    for crash_when_frozen in [false, true] {
        for crash_target in [false, true] {
            let mut c = cluster(true);
            c.tick(0);
            for i in 0..100 {
                let key = format!("k{i}");
                let r = c.table().routes[c.partition_of(&key) as usize].clone();
                c.handle(r.leader().unwrap(), &key, r.epoch, put("v"));
            }
            let r = c.table().routes[0].clone();
            let to = (1..=4).find(|n| !r.replicas.contains(n)).unwrap();
            // The follower is replaced; the leader is the copy's source.
            let id = c
                .start_migration(0, Some(r.replicas[1]), to, "test")
                .unwrap();
            c.advance(id, 100);
            while crash_when_frozen && c.migrations()[&id].phase != Phase::Frozen {
                c.advance(id, 100);
            }
            c.kill(if crash_target { to } else { r.replicas[0] });
            for _ in 0..100 {
                if let Advance::ReadyToFlip(_) = c.advance(id, 100) {
                    let _ = c.flip(id);
                }
            }
            assert_eq!(c.migrations()[&id].phase, Phase::Aborted);
            assert!(c.migrations()[&id].abort_reason.is_some());
            assert_eq!(c.table().routes[0], r, "the healthy copies stay");
            assert!(c.flip(id).is_err());
        }
    }
}

/// A move that is aborted without anyone being declared dead (a short
/// network cut) must be made up for, or the new node stays short of its
/// share and a drained node never becomes empty.
#[test]
fn regression_an_aborted_move_is_never_repeated() {
    let mut c = cluster(true);
    c.tick(0);
    c.add_node(5);
    let mut rb = Rebalancer::new(RebalanceConfig::default());
    rb.replan(&c, "node added");
    rb.start_ready(&mut c);
    let id = c.active_migrations()[0];
    c.isolate(5);
    c.advance(id, 10);
    assert_eq!(c.migrations()[&id].phase, Phase::Aborted);
    rb.run_to_completion(&mut c);
    assert!(!rb.idle(&c), "the moves wait for n5");
    c.heal(5);
    rb.run_to_completion(&mut c);
    assert!(rb.idle(&c));
    assert_eq!(c.replica_counts()[&5], 3, "16 replicas on 5 nodes");
    // Leadership is not handed to or from a node that is cut off either.
    let r = c.table().routes[0].clone();
    c.isolate(r.replicas[1]);
    assert!(c.transfer_leader(0, r.replicas[1]).is_err());
}

/// "Fewest moves" must not copy the same replica twice in one plan (first
/// to one node, then on to the next), nor start the second copy first.
#[test]
fn regression_plan_copies_one_replica_twice() {
    let mut c = Cluster::new(ClusterConfig::default(), &[1, 2, 3, 4]).unwrap();
    c.add_node(5);
    let mut rb = Rebalancer::new(RebalanceConfig::default());
    rb.replan(&c, "node added");
    rb.run_to_completion(&mut c);
    c.kill(2);
    c.tick(3_001);
    assert_eq!(rb.replan(&c, "node failed"), 27);
    let mut to: Vec<_> = rb
        .pending
        .iter()
        .filter_map(|a| match a {
            Action::Move {
                partition, from, ..
            } => Some((*partition, *from)),
            _ => None,
        })
        .collect();
    to.sort_unstable();
    to.dedup_by_key(|m| m.0);
    assert_eq!(to.len(), 27, "each partition moves once");
    rb.run_to_completion(&mut c);
    assert_eq!(rb.skipped, 0);
    assert!(c.replica_counts().values().all(|&v| v == 32));
}

/// With fewer nodes left than copies wanted, draining must add copies on
/// the nodes that stay, never take the drained node's copy away first.
#[test]
fn regression_drain_lowers_the_number_of_copies() {
    for strategy in [Strategy::MinimalMoves, Strategy::ModN] {
        let mut c = Cluster::new(ClusterConfig::default(), &[1, 2, 3]).unwrap();
        c.tick(0);
        c.drain(3);
        c.kill(2);
        c.tick(3_100);
        let mut rb = Rebalancer::new(RebalanceConfig {
            strategy,
            ..RebalanceConfig::default()
        });
        rb.replan(&c, "node failed");
        rb.run_to_completion(&mut c);
        // n3 holds two partitions in three, and keeps every copy.
        assert_eq!(c.table_counts()[&3].0, 42);
        for r in c.table().routes.iter().filter(|r| r.replicas.contains(&3)) {
            assert!(r.replicas.contains(&1), "no second copy: {r:?}");
        }
        // A new node lets the drain finish.
        c.add_node(4);
        rb.replan(&c, "node added");
        rb.run_to_completion(&mut c);
        assert_eq!(c.table_counts()[&3], (0, 0));
        assert!(c.table().routes.iter().all(|r| r.replicas.len() == 2));
    }
}

/// A partition written faster than the throttle copies must still finish
/// its move, and the log must hold only what the target has not replayed.
#[test]
fn regression_catch_up_never_ends_when_writes_outrun_the_copy() {
    let mut c = cluster(true);
    let r = c.table().routes[0].clone();
    let leader = r.leader().unwrap();
    let to = (1..=4).find(|n| !r.replicas.contains(n)).unwrap();
    let keys: Vec<String> = (0..200)
        .map(|i| format!("k{i}"))
        .filter(|k| c.partition_of(k) == 0)
        .collect();
    let id = c.start_migration(0, Some(leader), to, "test").unwrap();
    let mut steps = 0;
    let mut written = 0;
    // Each step replays one entry while two more are written.
    while !matches!(c.advance(id, 1), Advance::ReadyToFlip(_)) {
        steps += 1;
        assert!(steps <= MAX_CATCH_UP_STEPS + 2, "the move never ends");
        for _ in 0..2 {
            let key = &keys[written % keys.len()];
            c.handle(leader, key, r.epoch, put(&format!("v{written}")));
            written += 1;
        }
        let log = c.nodes()[&leader].replicas[&0].log.as_ref().unwrap();
        let replayed = c.migrations()[&id].log_entries as usize;
        assert_eq!(log.len(), written - replayed);
    }
    c.flip(id).unwrap();
    for (i, k) in keys.iter().enumerate() {
        let last = (0..written).rev().find(|w| w % keys.len() == i).unwrap();
        assert_eq!(c.read_authoritative(k).unwrap().value, format!("v{last}"));
    }
}

/// Finished moves must not pile up for the life of the service.
#[test]
fn regression_finished_migrations_pile_up() {
    let mut c = cluster(true);
    for _ in 0..300 {
        let r = c.table().routes[0].clone();
        let to = (1..=4).find(|n| !r.replicas.contains(n)).unwrap();
        let id = c.start_migration(0, r.leader(), to, "test").unwrap();
        while !matches!(c.advance(id, 1 << 20), Advance::ReadyToFlip(_)) {}
        c.flip(id).unwrap();
        assert_eq!(c.migrations()[&id].phase, Phase::Done);
    }
    assert_eq!(c.stats.moves_done, 300);
    assert!(c.migrations().len() <= FINISHED_MIGRATIONS_KEPT + 1);
}

/// The simulated throttle must charge the bytes a step copied. Charging a
/// full chunk for a partition's last, smaller piece made a 32 MiB/s cap copy
/// at 25 MiB/s, and every rebalance looked longer than it is.
#[test]
fn regression_throttle_charges_a_full_chunk_for_every_step() {
    let w = Workload {
        duration_ms: 12_000,
        rate_per_s: 200,
        add_node_at_ms: 1_000,
        kill_node_at_ms: 7_000,
        ..Workload::standard()
    };
    let reports: Vec<_> = standard_configs()[..3]
        .iter()
        .map(|cfg| simulate(&w, cfg))
        .collect();
    let r = &reports[2];
    let rate = r.add_mib / r.add_rebalance_s;
    assert!(rate > 30.0 && rate < 34.0, "{rate} MiB/s under a 32 cap");
    // And every configuration is compared on the same requests.
    assert!(reports.iter().all(|o| o.requests == r.requests));
}

/// A frozen partition (writes refused for the flip) must unfreeze when its
/// move is aborted.
#[test]
fn regression_frozen_partition_never_unfreezes_when_target_dies() {
    let mut c = cluster(true);
    c.tick(0);
    let r = c.table().routes[4].clone();
    let leader = r.leader().unwrap();
    let to = (1..=4).find(|n| !r.replicas.contains(n)).unwrap();
    let key = (0..100)
        .map(|i| format!("k{i}"))
        .find(|k| c.partition_of(k) == 4)
        .unwrap();
    let id = c.start_migration(4, Some(leader), to, "test").unwrap();
    while !matches!(c.advance(id, 1 << 20), Advance::ReadyToFlip(_)) {}
    assert!(matches!(
        c.handle(leader, &key, r.epoch, put("x")),
        Reply::TryAgain { .. }
    ));
    c.kill(to);
    c.tick(3_100);
    let rep = &c.nodes()[&leader].replicas[&4];
    assert!(!rep.frozen && rep.log.is_none());
    assert!(matches!(
        c.handle(leader, &key, r.epoch, put("x")),
        Reply::Written { .. }
    ));
}

/// The failure timeout must exceed the lease, or a follower is promoted
/// while the old leader still believes it may serve: two leaders.
#[test]
fn regression_promotion_before_lease_expiry_creates_two_leaders() {
    for (lease, timeout) in [(2_000, 2_000), (3_000, 2_000)] {
        let cfg = ClusterConfig {
            lease_ms: lease,
            failure_timeout_ms: timeout,
            ..ClusterConfig::default()
        };
        assert!(
            Cluster::new(cfg, &[1, 2]).is_err(),
            "lease {lease}, timeout {timeout}"
        );
    }
    // With the defaults, the old leader's lease has run out before the
    // promotion (checked step by step in the integration suite).
    let d = ClusterConfig::default();
    assert!(d.failure_timeout_ms > d.lease_ms);
}

/// Load-based rebalancing without a minimum gain and a cooldown moves
/// partitions back and forth on noise.
#[test]
fn regression_hot_spot_partition_flaps_without_hysteresis() {
    let (naive, naive_flaps) = hot_spot_windows(HotSpotPolicy::new(1.1, 0.0, 0), 30, 5);
    let (damped, damped_flaps) = hot_spot_windows(HotSpotPolicy::new(1.3, 0.1, 3), 30, 5);
    assert!(naive.len() >= 10 && naive_flaps > 0, "{naive:?}");
    assert_eq!(damped_flaps, 0, "{damped:?}");
    assert!(damped.len() <= 2, "{damped:?}");
}

/// A metric label must never be the key (one time series per key would
/// grow without bound).
#[test]
fn regression_unbounded_metric_labels_from_keys() {
    let s = Service::new(ServiceConfig {
        preload_keys: 10,
        ..ServiceConfig::default()
    })
    .unwrap();
    let mut put_req = req("PUT", "/kv/warm", &[]);
    put_req.body = b"v".to_vec();
    s.handle(&put_req);
    s.handle(&req("GET", "/kv/warm", &[]));
    s.handle(&req("GET", "/kv/missing", &[]));
    let before = s.render_metrics().lines().count();
    for i in 0..300 {
        let mut r = req("PUT", &format!("/kv/user:{i}"), &[]);
        r.body = b"v".to_vec();
        s.handle(&r);
        s.handle(&req("GET", &format!("/kv/user:{i}"), &[]));
        s.handle(&req("GET", &format!("/kv/nobody:{i}"), &[]));
    }
    let text = s.render_metrics();
    assert_eq!(
        text.lines().count(),
        before,
        "metric series grew with the number of keys"
    );
    assert!(!text.contains("user:"));
}

/// The gateway follows `MOVED` and retries `UNAVAILABLE`, but a partition
/// with no live replica must fail after a bounded number of attempts, not
/// loop.
#[test]
fn regression_redirect_loop_bounded() {
    let s = Service::new(ServiceConfig {
        preload_keys: 10,
        cluster: ClusterConfig {
            partitions: 4,
            ..ClusterConfig::default()
        },
        ..ServiceConfig::default()
    })
    .unwrap();
    // Partition 0 lives on n1 and n2; crash both.
    s.handle(&req("POST", "/admin/kill", &[("node", "1")]));
    s.handle(&req("POST", "/admin/kill", &[("node", "2")]));
    let key = (0..100)
        .map(|i| format!("k{i}"))
        .find(|k| partitioning_rebalancing::cluster::partition_of(k, 4) == 0)
        .unwrap();
    let r = s.handle(&req("GET", &format!("/kv/{key}"), &[]));
    assert_eq!(r.status, 503, "{}", r.body);
    assert_eq!(
        s.metrics().kv.get(&["get", "unavailable"]),
        8,
        "exactly 8 attempts"
    );
}

/// Keys that arrive in order (timestamps, counters) all land in the last
/// range: range partitioning alone does not spread such writes.
#[test]
fn regression_sequential_keys_hit_only_the_last_range() {
    let mut t = RangeTable::new(0, 500, u64::MAX);
    let mut last = 0;
    for i in 0..5_000 {
        let k = format!("event:{i:08}");
        if t.find(&k).0 == t.ranges().len() - 1 {
            last += 1;
        }
        t.insert(&k);
    }
    assert_eq!(last, 5_000);
    assert!(t.ranges().len() >= 10);
}
