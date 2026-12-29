//! One test per bug that is easy to reintroduce. Each name says the bug.
//!
//! Author: Animesh Kumar Dubey

use crate::scenarios;
use cap_consistency_levels::checker::{check_linearizable, HKind, HOp};
use cap_consistency_levels::cluster::{
    Cl, Cluster, ClusterConfig, CrdtOp, Outcome, ReadRepair, Request,
};
use cap_consistency_levels::crdt::OrSet;
use cap_consistency_levels::server::{endpoint, KvService};
use cap_consistency_levels::session::Session;
use cap_consistency_levels::version::{merge_into, Resolution, Ts, VClock, Val, Version};

fn quiet() -> ClusterConfig {
    ClusterConfig {
        anti_entropy_ms: None,
        ..ClusterConfig::two_regions()
    }
}

/// Bug: the checker treated an operation that returned at the very
/// microsecond another was invoked as concurrent with it, so a read that
/// started as an earlier read finished could return an older value and
/// still pass. Found by the QUORUM-without-read-repair run of example 2.
#[test]
fn regression_checker_treats_touching_operations_as_concurrent() {
    use HKind::{Read, Write};
    let h = vec![
        HOp::new(1, "x", Write, 0, 1, Outcome::Ok, 1),
        HOp::new(1, "x", Write, 2, 1_000, Outcome::Timeout, 2),
        HOp::new(2, "x", Read, 5, 10, Outcome::Ok, 2),
        HOp::new(3, "x", Read, 10, 12, Outcome::Ok, 1),
    ];
    assert!(!check_linearizable(&h, 10_000).linearizable());
    let g = scenarios::linearizability();
    assert_eq!(g["cluster_runs"][0]["linearizable"], false);
}

/// Bug: a write that timed out was recorded as failed, so a later read
/// that saw it was flagged as a violation (and a checker tuned to that
/// would accept reads of writes that never happened). A timeout is an
/// unknown outcome.
#[test]
fn regression_timed_out_write_treated_as_failed() {
    use HKind::{Read, Write};
    let unknown = vec![
        HOp::new(1, "x", Write, 0, 1_000, Outcome::Timeout, 1),
        HOp::new(2, "x", Read, 2_000, 2_010, Outcome::Ok, 0),
        HOp::new(2, "x", Read, 5_000, 5_010, Outcome::Ok, 1),
    ];
    assert!(check_linearizable(&unknown, 10_000).linearizable());
    let mut failed = unknown.clone();
    failed[0].outcome = Outcome::Unavailable;
    assert!(!check_linearizable(&failed, 10_000).linearizable());
}

/// Bug: QUORUM reads answered without writing the newest value back to the
/// stale replicas they saw. A later QUORUM read can then miss it: reads go
/// back in time even though R + W > N.
#[test]
fn regression_quorum_read_without_repair_goes_back_in_time() {
    let g = scenarios::linearizability();
    let off = &g["cluster_runs"][0];
    let on = &g["cluster_runs"][1];
    assert_eq!(
        (
            off["ops"][2]["value"].as_str(),
            off["ops"][3]["value"].as_str()
        ),
        (Some("v2"), Some("v1"))
    );
    assert_eq!(on["linearizable"], true);
    assert_eq!(on["ops"][3]["value"], "v2");
}

/// Bug: a replica already believed down got a hint when the write arrived
/// and another one when the write timed out, so every write during an
/// outage was replayed twice and the hint store grew twice as fast.
#[test]
fn regression_hint_stored_twice_for_a_replica_believed_down() {
    let mut c = Cluster::new(quiet());
    c.set_crashed(4, true);
    c.advance(2_000);
    assert!(c.exec(Request::put(1, 0, "k", "v", Cl::Quorum)).ok());
    c.advance(1_500); // past the write's timeout
    assert_eq!(c.stats.hints_stored, 1);
    assert_eq!(c.pending_hints(), 1);
}

/// Bug: the coordinator was the first home replica in the client's region
/// even when that node was crashed, so a QUORUM write timed out although
/// four replicas were healthy. A driver skips nodes that refuse
/// connections.
#[test]
fn regression_coordinator_chosen_on_a_crashed_node() {
    let mut c = Cluster::new(quiet());
    let key = (0..100)
        .map(|i| format!("k{i}"))
        .find(|k| c.ring().replicas(k)[0] == 2)
        .unwrap();
    c.set_crashed(2, true);
    c.advance(2_000);
    let w = c.exec(Request::put(1, 0, &key, "v", Cl::Quorum));
    assert_eq!(w.outcome, Outcome::Ok);
    assert_ne!(w.coordinator, 2);
}

/// Bug: LOCAL_QUORUM counted acknowledgements from any region, so it
/// waited for the other region's replicas when they were faster to answer
/// and promised overlap it did not have.
#[test]
fn regression_local_quorum_counts_remote_acks() {
    let rf = [3, 2];
    let region = |n: usize| if n < 3 { 0 } else { 1 };
    assert!(!Cl::LocalQuorum.satisfied(&[0, 3, 4], region, &rf, 0));
    assert!(Cl::LocalQuorum.satisfied(&[0, 1], region, &rf, 0));
    assert!(Cl::LocalQuorum.satisfied(&[3, 4], region, &rf, 1));
    assert!(!Cl::LocalQuorum.satisfied(&[0, 1, 2, 3], region, &rf, 1));
}

/// Bug: under sloppy quorum, R + W > N was still assumed to give fresh
/// reads. Fallback nodes are not the home replicas a later read asks.
#[test]
fn regression_sloppy_quorum_breaks_r_plus_w_overlap() {
    let g = scenarios::sloppy_quorum();
    let sloppy = &g["runs"][1];
    assert_eq!(sloppy["write_during_partition"]["outcome"], "ok");
    assert_eq!(sloppy["read_on_home_side"]["outcome"], "ok");
    assert_eq!(sloppy["read_on_home_side"]["value"], "v1");
}

/// Bug: replaying a hint gave it the replay time as its timestamp, so an
/// old hinted write overwrote a newer one under last writer wins.
#[test]
fn regression_hints_replayed_with_new_timestamp() {
    let mut c = Cluster::new(quiet());
    c.set_crashed(4, true);
    c.advance(2_000);
    assert!(c
        .exec(Request::put(1, 0, "k", "old", Cl::Quorum).via(0))
        .ok());
    // a0's hint to b1 will take 3 s to arrive.
    c.net.set_link_delay(0, 4, 3_000_000);
    c.set_crashed(4, false);
    c.advance(2_500); // detector sees b1, the hint is on its way
    assert!(c.exec(Request::put(2, 0, "k", "new", Cl::All).via(1)).ok());
    c.advance(5_000);
    assert!(c.stats.hints_delivered >= 1);
    assert_eq!(c.replica_versions(4, "k")[0].val, Val::Str("new".into()));
}

/// Bug: the vector clock's actor was the coordinator node, so two clients
/// writing through the same coordinator from the same context produced a
/// clock chain and the first write silently disappeared. Actors are
/// clients: the writes are concurrent siblings.
#[test]
fn regression_vector_clock_per_coordinator_loses_concurrent_write() {
    let mut c = Cluster::new(ClusterConfig {
        resolution: Resolution::VectorClock,
        ..quiet()
    });
    c.exec(Request::put(9, 0, "k", "base", Cl::All));
    let ctx = c.exec(Request::get(1, 0, "k", Cl::All)).context();
    c.exec(
        Request::put(1, 0, "k", "alice", Cl::All)
            .via(0)
            .with_context(ctx.clone()),
    );
    c.exec(
        Request::put(2, 0, "k", "bob", Cl::All)
            .via(0)
            .with_context(ctx),
    );
    let mut s = c.exec(Request::get(3, 0, "k", Cl::All)).siblings();
    s.sort();
    assert_eq!(s, vec!["alice", "bob"]);
}

/// Bug: delivering the same version twice, or two versions in a different
/// order on two replicas, left the replicas with different states that
/// anti-entropy then exchanged forever.
#[test]
fn regression_duplicate_and_reordered_writes_diverge() {
    let v = |val: &str, micros: u64, actor: u64| {
        let mut clock = VClock::new();
        clock.bump(actor, 1);
        Version::register(val, Ts { micros, node: 0 }, clock, micros)
    };
    let (a, b, d) = (v("a", 10, 1), v("b", 20, 2), v("d", 15, 3));
    for mode in [Resolution::Lww, Resolution::VectorClock] {
        let mut x = Vec::new();
        for w in [&a, &b, &d, &a, &b] {
            merge_into(&mut x, w, mode);
        }
        let mut y = Vec::new();
        for w in [&d, &b, &a, &d] {
            merge_into(&mut y, w, mode);
        }
        x.sort_by_key(|v| v.ts);
        y.sort_by_key(|v| v.ts);
        assert_eq!(x, y, "{}", mode.as_str());
    }
}

/// Bug: an OR-set merged by plain union: a replica that had not seen a
/// remove brought the removed item back on every merge.
#[test]
fn regression_orset_union_resurrects_removed_items() {
    let mut a = OrSet::new();
    a.add(0, "eggs");
    let b = a.clone();
    a.remove("eggs");
    let mut merged = a.clone();
    merged.merge(&b);
    assert!(!merged.contains("eggs"));
    let mut other_way = b.clone();
    other_way.merge(&a);
    assert!(!other_way.contains("eggs"));
}

/// Bug: a CRDT operation sent through a node that is not one of the key's
/// replicas was applied to that node's empty state and shipped, resetting
/// the counter. CRDT operations are coordinated by a home replica.
#[test]
fn regression_crdt_coordinated_by_a_non_replica_resets_state() {
    let mut c = Cluster::new(ClusterConfig {
        anti_entropy_ms: None,
        ..ClusterConfig::one_region(6, 3)
    });
    let home = c.ring().replicas("likes");
    let outsider = (0..6).find(|n| !home.contains(n)).unwrap();
    c.exec(Request::crdt(1, 0, "likes", CrdtOp::Incr(100), Cl::All));
    let r = c.exec(Request::crdt(2, 0, "likes", CrdtOp::Incr(1), Cl::Quorum).via(outsider));
    assert!(home.contains(&r.coordinator));
    c.advance(500);
    assert_eq!(
        c.exec(Request::get(3, 0, "likes", Cl::All))
            .value()
            .as_deref(),
        Some("101")
    );
}

/// Bug: a session read at level ONE ignored the token's version and
/// returned whatever the first replica had, so read-your-writes broke as
/// soon as the read went to a lagging replica.
#[test]
fn regression_session_token_ignored_by_one_read() {
    let mut c = Cluster::new(quiet());
    c.net.set_link_delay(3, 4, 300_000);
    let mut s = Session::new(1, 1, false);
    let w = c.exec(s.put("k", "mine", Cl::One).via(3));
    s.observe(&w);
    let r = c.exec(s.get("k", Cl::One).via(4));
    assert_eq!(r.value().as_deref(), Some("mine"));
}

/// Bug: a session read that could not find a fresh enough replica returned
/// the stale answer it had instead of refusing (a silent read-your-writes
/// violation during a partition).
#[test]
fn regression_session_read_returns_stale_instead_of_refusing() {
    let g = scenarios::sessions();
    let p = &g["during_partition_client_moved_to_eu_west"][1];
    assert_eq!(p["token"], true);
    assert_eq!(p["outcome"], "unavailable");
}

/// Bug: the HTTP request counter used the raw path as a label, so every
/// key and every scanner's random URL created a new time series.
#[test]
fn regression_unbounded_metric_labels_from_random_paths() {
    for p in ["/kv/a", "/kv/b/c", "/replicas/x"] {
        assert!(["kv", "replicas"].contains(&endpoint(p)));
    }
    for p in ["/wp-admin", "/kv2/a", "/../etc/passwd", ""] {
        assert_eq!(endpoint(p), "other");
    }
}

/// Bug: a retry loop without backoff hammered the refused side of a
/// partition: fifteen times the requests for the same work.
#[test]
fn regression_retry_without_backoff_amplifies_refusals() {
    let g = scenarios::loadtest();
    let rs = &g["retry_storm_quorum_eu_west_during_partition"];
    let with = rs["with_backoff"]["requests"].as_u64().unwrap();
    let without = rs["without_backoff"]["requests"].as_u64().unwrap();
    assert!(without > 10 * with, "{without} vs {with}");
}

/// Bug: the digest of a set held only its items, not the adds behind them,
/// so two replicas with the same item under different adds counted as equal
/// and were never repaired. A remove at ALL then left the item in place.
#[test]
fn regression_set_digest_ignores_the_adds_behind_an_item() {
    let mut c = Cluster::new(ClusterConfig {
        hints: false,
        ..ClusterConfig::two_regions()
    });
    c.partition_regions();
    c.advance(1_500);
    for region in [0, 1] {
        let op = CrdtOp::Add("eggs".into());
        assert!(c
            .exec(Request::crdt(1, region, "cart", op, Cl::LocalQuorum))
            .ok());
    }
    assert_eq!(c.divergent_keys(), ["cart"], "same item, different adds");
    c.heal();
    c.advance(30_000);
    assert!(c.divergent_keys().is_empty());
    let op = CrdtOp::Remove("eggs".into());
    assert!(c.exec(Request::crdt(2, 0, "cart", op, Cl::All)).ok());
    c.advance(10_000);
    let r = c.exec(Request::get(3, 0, "cart", Cl::All));
    assert_eq!(r.value().as_deref(), Some("[]"));
}

/// Bug: read repair wrote to a stand-in (sloppy quorum) as if it owned the
/// key. That copy was never handed off or updated, and a later partition
/// served it long after ALL had acknowledged a newer value.
#[test]
fn regression_read_repair_turns_a_stand_in_into_a_replica() {
    let mut c = Cluster::new(ClusterConfig {
        sloppy: true,
        ..ClusterConfig::one_region(6, 3)
    });
    let key = "user:42";
    let home = c.ring().replicas(key);
    let others: Vec<usize> = (0..6).filter(|n| !home.contains(n)).collect();
    // One home replica stays with the client and has v1; the two stand-ins
    // for the others have nothing until a read repairs them.
    assert!(c.exec(Request::put(1, 0, key, "v1", Cl::All)).ok());
    let mut groups = vec![0; 6];
    groups[home[1]] = 1;
    groups[home[2]] = 1;
    c.partition(groups);
    c.advance(1_500);
    let r = c.exec(Request::get(1, 0, key, Cl::Quorum).via(home[0]));
    assert_eq!(r.value().as_deref(), Some("v1"));
    c.advance(1_500);
    assert_eq!(c.stats.fallback_writes, 0, "a repair is not a sloppy write");
    c.heal();
    c.advance(10_000);
    assert_eq!(c.pending_handoffs(), 0);
    for n in others {
        assert!(
            c.replica_versions(n, key).is_empty(),
            "node {n} kept a copy"
        );
    }
}

/// Bug: with every node of the client's region crashed, the request went
/// to the first home replica without a look at whether that one was up.
#[test]
fn regression_crashed_region_sends_requests_to_a_crashed_node() {
    let mut c = Cluster::new(quiet());
    c.set_crashed(3, true);
    c.set_crashed(4, true);
    c.advance(3_000);
    for i in 0..100 {
        let r = c.exec(Request::get(1, 1, &format!("k{i}"), Cl::One));
        assert_eq!(r.outcome, Outcome::Ok, "k{i} through {}", r.coordinator);
    }
}

/// Bug: `/replicas/{key}` compared only the newest timestamp, so replicas
/// with different siblings were reported as converged.
#[test]
fn regression_replicas_with_different_siblings_reported_as_converged() {
    let mut c = Cluster::new(ClusterConfig {
        resolution: Resolution::VectorClock,
        hints: false,
        read_repair: ReadRepair::Off,
        ..quiet()
    });
    c.partition_regions();
    c.advance(1_500);
    assert!(c.exec(Request::put(1, 1, "k", "eu", Cl::One)).ok());
    c.heal();
    c.advance(1_500);
    assert!(c.exec(Request::put(2, 0, "k", "us", Cl::All)).ok());
    assert_eq!(c.min_replica_ts("k"), c.max_replica_ts("k"));
    let svc = KvService::with_cluster(c);
    let r = svc.handle(&cap_consistency_levels::http::Request {
        method: "GET".into(),
        path: "/replicas/k".into(),
        query: vec![],
        headers: vec![],
        body: vec![],
    });
    assert!(r.body.contains("\"converged\":false"), "{}", r.body);
}

/// Bug: a read of zero length that saw a timed-out write gave that write a
/// deadline one microsecond too early, and a correct history failed.
#[test]
fn regression_checker_cuts_a_timed_out_write_short_at_a_zero_length_read() {
    use HKind::{Read, Write};
    let h = vec![
        HOp::new(0, "x", Read, 6, 7, Outcome::Ok, 0),
        HOp::new(1, "x", Read, 6, 6, Outcome::Ok, 3),
        HOp::new(2, "x", Write, 5, 15, Outcome::Timeout, 3),
        HOp::new(5, "x", Write, 9, 11, Outcome::Ok, 6),
    ];
    assert!(check_linearizable(&h, 10_000).linearizable());
}
