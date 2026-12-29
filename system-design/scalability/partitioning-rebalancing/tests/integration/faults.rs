//! Failures injected on the cluster state machine (a virtual clock: every
//! time is set by the test) and on the load-test simulation.
//!
//! Author: Animesh Kumar Dubey

use partitioning_rebalancing::cluster::{
    Advance, Cluster, ClusterConfig, NodeId, Op, Phase, Reply,
};
use partitioning_rebalancing::planner::{RebalanceConfig, Rebalancer};
use partitioning_rebalancing::sim::{simulate, standard_configs, Workload};
use std::collections::BTreeMap;

fn put(value: &str) -> Op {
    Op::Put {
        value: value.into(),
        size: 100,
    }
}

/// Write through the partition's leader, as a client with a fresh table.
fn write(c: &mut Cluster, key: &str, value: &str) -> Reply {
    let p = c.partition_of(key);
    let r = c.table().routes[p as usize].clone();
    match r.leader() {
        Some(l) => c.handle(l, key, r.epoch, put(value)),
        None => Reply::Unavailable {
            reason: "no leader".into(),
        },
    }
}

fn filled(nodes: &[NodeId]) -> (Cluster, BTreeMap<String, String>) {
    let mut c = Cluster::new(ClusterConfig::default(), nodes).unwrap();
    let mut acked = BTreeMap::new();
    for i in 0..1_000 {
        let k = format!("key-{i}");
        if let Reply::Written { .. } = write(&mut c, &k, "v0") {
            acked.insert(k, "v0".to_string());
        }
    }
    (c, acked)
}

fn assert_all_acked(c: &Cluster, acked: &BTreeMap<String, String>) {
    for (k, v) in acked {
        let got = c.read_authoritative(k).map(|e| e.value);
        assert_eq!(
            got.as_deref(),
            Some(v.as_str()),
            "{k}: acknowledged write lost"
        );
    }
}

#[test]
fn the_source_dies_mid_copy_the_move_aborts_and_nothing_is_lost() {
    let (mut c, mut acked) = filled(&[1, 2, 3, 4]);
    c.tick(0);
    let p = 5;
    let route = c.table().routes[p].clone();
    let from = route.leader().unwrap();
    let to = (1..=4).find(|n| !route.replicas.contains(n)).unwrap();
    let id = c.start_migration(p as u32, Some(from), to, "test").unwrap();
    c.advance(id, 1_000);
    c.kill(from);
    // Writes to the partition fail until the failure is detected...
    let key = (0..1_000)
        .map(|i| format!("key-{i}"))
        .find(|k| c.partition_of(k) == p as u32)
        .unwrap();
    assert!(matches!(
        write(&mut c, &key, "v1"),
        Reply::Unavailable { .. }
    ));
    // ...then the follower is promoted and the move is aborted.
    assert_eq!(c.tick(3_100), vec![from]);
    assert_eq!(c.migrations()[&id].phase, Phase::Aborted);
    assert!(
        !c.nodes()[&to].replicas.contains_key(&(p as u32)),
        "the half-copied replica is dropped"
    );
    assert!(matches!(write(&mut c, &key, "v1"), Reply::Written { .. }));
    acked.insert(key, "v1".into());
    let mut rb = Rebalancer::new(RebalanceConfig::default());
    rb.replan(&c, "node failed");
    rb.run_to_completion(&mut c);
    assert!(c.table().routes.iter().all(|r| r.replicas.len() == 2));
    assert_all_acked(&c, &acked);
}

#[test]
fn the_target_dies_mid_copy_the_partition_keeps_serving() {
    let (mut c, mut acked) = filled(&[1, 2, 3, 4]);
    c.tick(0);
    let route = c.table().routes[3].clone();
    let to = (1..=4).find(|n| !route.replicas.contains(n)).unwrap();
    let id = c.start_migration(3, route.leader(), to, "test").unwrap();
    while !matches!(c.advance(id, 500), Advance::ReadyToFlip(_)) {}
    // Frozen for the flip; then the target crashes.
    let key = (0..1_000)
        .map(|i| format!("key-{i}"))
        .find(|k| c.partition_of(k) == 3)
        .unwrap();
    assert!(matches!(write(&mut c, &key, "v1"), Reply::TryAgain { .. }));
    c.kill(to);
    c.tick(3_100);
    assert_eq!(c.migrations()[&id].phase, Phase::Aborted);
    assert_eq!(
        c.table().routes[3].replicas,
        route.replicas,
        "the partition never moved"
    );
    assert!(
        matches!(write(&mut c, &key, "v1"), Reply::Written { .. }),
        "unfrozen after the abort"
    );
    acked.insert(key, "v1".into());
    assert_all_acked(&c, &acked);
}

#[test]
fn an_isolated_leader_stops_serving_before_anyone_replaces_it() {
    let (mut c, _) = filled(&[1, 2, 3, 4]);
    c.tick(1_000);
    let p = 0u32;
    let old = c.table().routes[p as usize].clone();
    let old_leader = old.leader().unwrap();
    let key = (0..1_000)
        .map(|i| format!("key-{i}"))
        .find(|k| c.partition_of(k) == p)
        .unwrap();
    c.isolate(old_leader);
    let mut promoted_at = None;
    for t in (1_000..=6_000).step_by(50) {
        c.tick(t);
        let now = c.table().routes[p as usize].clone();
        let old_serves = matches!(
            c.handle(old_leader, &key, old.epoch, Op::Get),
            Reply::Found(_)
        );
        let new_serves = now.leader() != Some(old_leader)
            && matches!(
                c.handle(now.leader().unwrap(), &key, now.epoch, Op::Get),
                Reply::Found(_)
            );
        assert!(!(old_serves && new_serves), "two leaders at t={t} ms");
        if new_serves && promoted_at.is_none() {
            promoted_at = Some(t);
        }
        if t <= 3_000 {
            assert!(
                old_serves,
                "the lease (to 3,000 ms) is still valid at t={t}"
            );
        }
    }
    assert_eq!(
        promoted_at,
        Some(4_050),
        "declared dead once silent for more than 3 s"
    );
}

#[test]
fn a_short_partition_heals_without_a_failover() {
    let (mut c, acked) = filled(&[1, 2, 3, 4]);
    c.tick(1_000);
    let before = c.table().clone();
    c.isolate(2);
    c.tick(2_500); // silent 1.5 s: under the 3 s failure timeout
    c.heal(2);
    assert!(c.tick(5_000).is_empty());
    assert_eq!(
        c.table().routes,
        before.routes,
        "no promotion, no epoch change"
    );
    assert_eq!(c.stats.promotions, 0);
    assert_all_acked(&c, &acked);
}

#[test]
fn a_node_back_after_being_declared_dead_rejoins_empty() {
    let (mut c, acked) = filled(&[1, 2, 3, 4]);
    c.tick(1_000);
    c.isolate(2);
    assert_eq!(c.tick(4_100), vec![2]);
    c.heal(2);
    assert!(
        c.nodes()[&2].replicas.is_empty(),
        "its copies are stale and dropped"
    );
    let mut rb = Rebalancer::new(RebalanceConfig::default());
    rb.replan(&c, "node failed");
    rb.run_to_completion(&mut c);
    assert!(
        c.replica_counts()[&2] > 0,
        "it is refilled by the rebalancer"
    );
    assert_all_acked(&c, &acked);
    // Only the link of a crashed node can come back: it stays dead.
    c.kill(3);
    c.tick(8_000);
    c.heal(3);
    assert!(c.nodes()[&3].declared_dead && !c.nodes()[&3].up);
}

fn small() -> Workload {
    Workload {
        duration_ms: 12_000,
        rate_per_s: 500,
        keys: 2_000,
        add_node_at_ms: 3_000,
        kill_node_at_ms: 7_000,
        ..Workload::standard()
    }
}

#[test]
fn simulation_join_and_crash_lose_nothing_when_fenced() {
    for cfg in &standard_configs()[..3] {
        let r = simulate(&small(), cfg);
        assert_eq!(r.ok + r.failed, r.requests, "{}", cfg.name);
        assert_eq!(
            (r.lost_writes, r.stale_reads),
            (0, 0),
            "{}: {r:?}",
            cfg.name
        );
        assert!(r.promotions > 0, "{}", cfg.name);
    }
}

#[test]
fn simulation_unthrottled_moves_hurt_p99_more_than_throttled() {
    // Partitions of the real size (4.9 MiB): with a tenth of the data a
    // whole move fits in one short burst.
    let w = Workload {
        keys: 20_000,
        ..small()
    };
    let cfgs = standard_configs();
    let unthrottled = simulate(&w, &cfgs[1]);
    let throttled = simulate(&w, &cfgs[2]);
    assert!(
        unthrottled.p99_add_us > 3 * throttled.p99_add_us,
        "{} vs {}",
        unthrottled.p99_add_us,
        throttled.p99_add_us
    );
    assert!(unthrottled.add_rebalance_s < throttled.add_rebalance_s);
}
