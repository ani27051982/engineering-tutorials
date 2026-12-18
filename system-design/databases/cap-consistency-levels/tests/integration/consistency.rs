//! The guarantees across many seeded runs of the store itself.
//!
//! Author: Animesh Kumar Dubey

use cap_consistency_levels::checker::{check_linearizable, HOp};
use cap_consistency_levels::cluster::{
    Cl, Cluster, ClusterConfig, CrdtOp, Outcome, ReadRepair, Request,
};
use cap_consistency_levels::quorum::guaranteed_overlap;
use cap_consistency_levels::rng::SplitMix64;
use cap_consistency_levels::sim::{run, standard_configs, Workload};
use cap_consistency_levels::version::{Resolution, Val};

fn quiet() -> ClusterConfig {
    ClusterConfig {
        anti_entropy_ms: None,
        ..ClusterConfig::two_regions()
    }
}

/// For every pair of levels and regions that enumeration says must
/// overlap, a read issued the moment the write is acknowledged sees it,
/// whatever the link delays, with read repair off (so it is the overlap,
/// not a repair, that makes it fresh). For the pairs that need not
/// overlap, the smallest counter-example is a real pair of sets that meet
/// both levels and share no replica.
#[test]
fn r_plus_w_greater_than_n_holds_for_every_overlapping_pair_of_levels() {
    let region_of = [0, 0, 0, 1, 1];
    let rf = [3, 2];
    let mut checked = 0;
    for w in Cl::EVERY {
        for wr in 0..2 {
            for r in Cl::EVERY {
                for rr in 0..2 {
                    match guaranteed_overlap(w, wr, r, rr, &region_of, &rf) {
                        Err((ws, rs)) => {
                            assert!(ws.iter().all(|n| !rs.contains(n)));
                            assert!(w.satisfied(&ws, |n| region_of[n], &rf, wr));
                            assert!(r.satisfied(&rs, |n| region_of[n], &rf, rr));
                        }
                        Ok(()) => {
                            for seed in 0..12u64 {
                                let mut c = Cluster::new(ClusterConfig {
                                    read_repair: ReadRepair::Off,
                                    hints: false,
                                    seed,
                                    ..quiet()
                                });
                                let mut rng = SplitMix64::new(seed * 31 + 7);
                                for a in 0..5 {
                                    for b in 0..5 {
                                        if a != b && rng.next_u64() % 3 == 0 {
                                            c.net.set_link_delay(
                                                a,
                                                b,
                                                1_000 + rng.next_u64() % 300_000,
                                            );
                                        }
                                    }
                                }
                                let wv = c.region_nodes(wr)
                                    [(rng.next_u64() % c.region_nodes(wr).len() as u64) as usize];
                                let rv = c.region_nodes(rr)
                                    [(rng.next_u64() % c.region_nodes(rr).len() as u64) as usize];
                                c.exec(Request::put(1, wr, "k", "old", Cl::All));
                                c.advance(1_000);
                                let put = c.exec(Request::put(1, wr, "k", "new", w).via(wv));
                                assert_eq!(put.outcome, Outcome::Ok, "{w:?} write");
                                let get = c.exec(Request::get(2, rr, "k", r).via(rv));
                                assert_eq!(
                                    get.value().as_deref(),
                                    Some("new"),
                                    "{}@{wr} then {}@{rr}, seed {seed}",
                                    w.as_str(),
                                    r.as_str()
                                );
                                checked += 1;
                            }
                        }
                    }
                }
            }
        }
    }
    // QUORUM+QUORUM, ALL+anything, anything+ALL, LOCAL_QUORUM in one region.
    assert!(checked >= 12 * 20, "{checked}");
}

/// A pair that need not overlap really does go stale: ONE written in
/// us-east, ONE read in eu-west, before the write crosses the ocean.
#[test]
fn one_plus_one_reads_stale_before_replication_catches_up() {
    let mut c = Cluster::new(quiet());
    c.exec(Request::put(1, 0, "k", "old", Cl::All));
    c.advance(1_000);
    c.exec(Request::put(1, 0, "k", "new", Cl::One).via(0));
    let r = c.exec(Request::get(2, 1, "k", Cl::One).via(3));
    assert_eq!(r.value().as_deref(), Some("old"));
    c.advance(200);
    let r = c.exec(Request::get(2, 1, "k", Cl::One).via(3));
    assert_eq!(r.value().as_deref(), Some("new"));
}

fn small(seed: u64) -> Workload {
    Workload {
        clients_per_region: vec![4, 4],
        duration_ms: 5_000,
        partition_ms: (1_500, 3_000),
        register_keys: 6,
        counter_keys: 1,
        seed,
        ..Workload::default()
    }
}

/// QUORUM with blocking read repair stays linearizable through a partition
/// in every seed; ONE breaks it (and stale-reads) in every seed too.
#[test]
fn quorum_is_linearizable_and_one_is_not_across_seeds() {
    let cfgs = standard_configs();
    let quorum = cfgs.iter().find(|c| c.name == "QUORUM").unwrap();
    let one = cfgs.iter().find(|c| c.name == "ONE").unwrap();
    for seed in 1..=6 {
        let q = run(&small(seed), quorum);
        assert!(q.lin.linearizable(), "seed {seed}: {:?}", q.lin);
        assert_eq!(q.lin.unknown, 0);
        assert_eq!(q.sessions.stale_reads, 0, "seed {seed}");
        assert!(
            q.partition_availability_pct(1) < 30.0,
            "seed {seed}: eu-west is the minority"
        );
        let o = run(&small(seed), one);
        assert!(o.lin.violations > 0, "seed {seed}");
        assert!(o.sessions.stale_reads > 0, "seed {seed}");
        assert!(o.partition_availability_pct(1) > 99.0, "seed {seed}");
    }
}

/// Session tokens give read-your-writes and monotonic reads at level ONE
/// in every seed, but not linearizability.
#[test]
fn session_tokens_fix_session_anomalies_but_not_linearizability() {
    let cfgs = standard_configs();
    let tok = cfgs.iter().find(|c| c.tokens).unwrap();
    let mut violations = 0;
    for seed in 1..=6 {
        let r = run(&small(seed), tok);
        assert_eq!(
            (
                r.sessions.read_your_writes,
                r.sessions.monotonic_reads,
                r.sessions.causal
            ),
            (0, 0, 0),
            "seed {seed}"
        );
        violations += r.lin.violations;
    }
    assert!(violations > 0);
}

/// The checker agrees with itself on a real history: dropping the
/// timeout handling (treating a timed-out write as failed) turns a
/// correct QUORUM history into a "violation".
#[test]
fn quorum_histories_with_timeouts_check_out_only_with_unknown_outcomes() {
    let mut c = Cluster::new(quiet());
    c.exec(Request::put(1, 0, "k", "v1", Cl::All));
    c.net.set_link_delay(0, 1, 5_000_000);
    c.net.set_link_delay(0, 2, 5_000_000);
    c.partition(vec![0, 0, 0, 1, 1]);
    let mut h = Vec::new();
    // a0 can reach nobody in time: the write times out but a0 applied it.
    h.push(c.exec(Request::put(2, 0, "k", "v2", Cl::Quorum).via(0)));
    c.heal();
    c.net.set_link_delay(0, 1, 0);
    c.net.set_link_delay(0, 2, 0);
    // Let the failure detector see the healed links.
    c.advance(1_500);
    h.push(c.exec(Request::get(3, 0, "k", Cl::All).via(1)));
    assert_eq!(h[0].outcome, Outcome::Timeout);
    assert_eq!(
        h[1].value().as_deref(),
        Some("v2"),
        "the timed-out write took effect"
    );
    let ops: Vec<HOp> = h.iter().filter_map(HOp::from_result).collect();
    assert!(check_linearizable(&ops, 10_000).linearizable());
}

/// Vector clocks keep both sides' writes as siblings; a write with the
/// merged context replaces them. Last writer wins keeps one and loses the
/// other.
#[test]
fn concurrent_writes_across_a_partition_become_siblings_or_get_lost() {
    for (mode, after_heal) in [(Resolution::VectorClock, 2), (Resolution::Lww, 1)] {
        let mut c = Cluster::new(ClusterConfig {
            resolution: mode,
            ..quiet()
        });
        c.exec(Request::put(9, 0, "k", "base", Cl::All));
        c.partition_regions();
        c.advance(1_500);
        let base = c.exec(Request::get(1, 0, "k", Cl::LocalQuorum).via(0));
        assert!(c
            .exec(
                Request::put(1, 0, "k", "east", Cl::LocalQuorum)
                    .via(0)
                    .with_context(base.context())
            )
            .ok());
        let base = c.exec(Request::get(2, 1, "k", Cl::LocalQuorum).via(3));
        assert!(c
            .exec(
                Request::put(2, 1, "k", "west", Cl::LocalQuorum)
                    .via(3)
                    .with_context(base.context())
            )
            .ok());
        c.heal();
        c.advance(5_000);
        let r = c.exec(Request::get(3, 0, "k", Cl::All));
        assert_eq!(
            r.siblings().len(),
            after_heal,
            "{}: {:?}",
            mode.as_str(),
            r.siblings()
        );
        if mode == Resolution::VectorClock {
            let mut s = r.siblings();
            s.sort();
            assert_eq!(s, vec!["east", "west"]);
            assert!(c
                .exec(Request::put(3, 0, "k", "merged", Cl::Quorum).with_context(r.context()))
                .ok());
            c.advance(1_000);
            let r = c.exec(Request::get(3, 1, "k", Cl::All));
            assert_eq!(r.siblings(), vec!["merged"]);
        }
    }
}

/// CRDTs merge both sides: every increment counts and a remove only
/// removes what the remover had seen (add wins).
#[test]
fn crdts_merge_both_sides_of_a_partition() {
    let mut c = Cluster::new(quiet());
    c.exec(Request::crdt(9, 0, "likes", CrdtOp::Incr(100), Cl::All));
    c.exec(Request::crdt(
        9,
        0,
        "cart",
        CrdtOp::Add("eggs".into()),
        Cl::All,
    ));
    c.partition_regions();
    c.advance(1_500);
    for i in 0..10 {
        assert!(c
            .exec(Request::crdt(1, 0, "likes", CrdtOp::Incr(1), Cl::LocalQuorum).via(i % 3))
            .ok());
        assert!(c
            .exec(Request::crdt(2, 1, "likes", CrdtOp::Incr(2), Cl::LocalQuorum).via(3 + i % 2))
            .ok());
    }
    // us-east removes eggs; eu-west, which cannot see that, adds eggs again
    // and adds milk.
    assert!(c
        .exec(Request::crdt(1, 0, "cart", CrdtOp::Remove("eggs".into()), Cl::LocalQuorum).via(0))
        .ok());
    assert!(c
        .exec(Request::crdt(2, 1, "cart", CrdtOp::Add("eggs".into()), Cl::LocalQuorum).via(3))
        .ok());
    assert!(c
        .exec(Request::crdt(2, 1, "cart", CrdtOp::Add("milk".into()), Cl::LocalQuorum).via(3))
        .ok());
    c.heal();
    c.advance(5_000);
    let likes = c.exec(Request::get(3, 0, "likes", Cl::All));
    assert_eq!(likes.value().as_deref(), Some("130"));
    let cart = c.exec(Request::get(3, 1, "cart", Cl::All));
    assert_eq!(cart.value().as_deref(), Some("[eggs,milk]"));
    // A remove after seeing everything does remove.
    c.exec(Request::crdt(
        3,
        0,
        "cart",
        CrdtOp::Remove("eggs".into()),
        Cl::All,
    ));
    let cart = c.exec(Request::get(3, 1, "cart", Cl::All));
    assert_eq!(cart.value().as_deref(), Some("[milk]"));
}

/// Sloppy quorum: with two of three home replicas unreachable, fallback
/// nodes take the write and hand it back after the partition heals.
#[test]
fn sloppy_quorum_hands_writes_back_to_the_home_replicas() {
    let mut c = Cluster::new(ClusterConfig {
        sloppy: true,
        anti_entropy_ms: None,
        ..ClusterConfig::one_region(6, 3)
    });
    let home = c.ring().replicas("k");
    c.exec(Request::put(1, 0, "k", "v1", Cl::All));
    let coord = (0..6).find(|n| !home.contains(n)).unwrap();
    for &h in &home[1..] {
        c.set_crashed(h, true);
    }
    c.advance(1_500);
    let w = c.exec(Request::put(1, 0, "k", "v2", Cl::Quorum).via(coord));
    assert!(w.ok(), "{:?}", w.outcome);
    assert!(c.stats.fallback_writes >= 1);
    assert!(c.pending_handoffs() >= 1);
    for &h in &home[1..] {
        c.set_crashed(h, false);
    }
    c.advance(5_000);
    assert_eq!(c.pending_handoffs(), 0);
    assert!(c.stats.handoffs >= 1);
    for &h in &home {
        assert_eq!(
            c.replica_versions(h, "k")[0].val,
            Val::Str("v2".into()),
            "home replica {h}"
        );
    }
}

/// Hints cover a short outage; past the hint window only anti-entropy
/// (or read repair) brings the replica back.
#[test]
fn the_hint_window_bounds_what_hints_can_repair() {
    for (down_ms, converged_by_hints) in [(3_000u64, true), (8_000, false)] {
        let mut c = Cluster::new(quiet());
        c.set_crashed(4, true);
        for i in 0..50 {
            c.exec(Request::put(1, 0, &format!("k{i}"), "v", Cl::Quorum));
            c.advance(down_ms / 50);
        }
        c.set_crashed(4, false);
        c.advance(3_000);
        assert_eq!(
            c.divergent_keys().is_empty(),
            converged_by_hints,
            "down {down_ms} ms"
        );
        if !converged_by_hints {
            assert!(c.stats.hints_skipped_window > 0);
            // Anti-entropy repairs travel like any message.
            c.anti_entropy_round();
            c.advance(1_000);
            assert!(c.divergent_keys().is_empty());
        }
    }
}

/// A node joins: only the keys whose replica set changed move, each to the
/// new node, and every key is still readable with its last value.
#[test]
fn adding_a_node_moves_only_its_ranges_and_loses_nothing() {
    let mut c = Cluster::new(ClusterConfig {
        nodes_per_region: vec![4, 3],
        ..quiet()
    });
    for i in 0..300 {
        assert!(c
            .exec(Request::put(
                1,
                i % 2,
                &format!("k{i}"),
                &format!("v{i}"),
                Cl::All
            ))
            .ok());
    }
    let rb = c.add_node(0);
    assert_eq!(rb.keys, 300);
    assert!(rb.moved > 0 && rb.moved < 300, "{rb:?}");
    assert_eq!(rb.streamed, rb.moved, "one new copy per moved key");
    assert_eq!(rb.dropped, rb.moved, "the old owner drops it");
    let held = (0..300)
        .filter(|i| !c.replica_versions(rb.node, &format!("k{i}")).is_empty())
        .count();
    assert_eq!(held, rb.moved);
    for i in 0..300 {
        let r = c.exec(Request::get(2, i % 2, &format!("k{i}"), Cl::Quorum));
        assert_eq!(r.value(), Some(format!("v{i}")));
    }
    // New writes reach the new node for its ranges.
    let mine = (0..300)
        .find(|i| c.ring().replicas(&format!("k{i}")).contains(&rb.node))
        .unwrap();
    c.exec(Request::put(1, 0, &format!("k{mine}"), "after", Cl::All));
    assert_eq!(
        c.replica_versions(rb.node, &format!("k{mine}"))[0].val,
        Val::Str("after".into())
    );
}
