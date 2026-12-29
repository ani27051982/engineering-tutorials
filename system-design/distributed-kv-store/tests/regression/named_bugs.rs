//! One test per bug that is easy to reintroduce. Each name says the bug.
//!
//! Author: Animesh Kumar Dubey

use kvstore::cluster::{Cluster, Config, Consistency, KvError, MAX_SIBLINGS};
use kvstore::merkle::MerkleTree;
use kvstore::node::{reconcile, Node, StoreOutcome, Versioned};
use kvstore::ring::Ring;
use kvstore::vclock::VClock;

const NODES: [&str; 5] = ["a", "b", "c", "d", "e"];

fn cluster(cfg: Config) -> Cluster {
    Cluster::new(cfg, &NODES).unwrap()
}

fn vc(e: &[(&str, u64)]) -> VClock {
    VClock::from_entries(e)
}

/// Bug: concurrent writes resolved by "last writer wins", so one client's
/// update silently disappears.
#[test]
fn regression_concurrent_writes_lose_one_update() {
    let mut c = cluster(Config::default());
    let base = c.put("k", "base", &VClock::new()).unwrap().clock;
    let p = c.preference_list("k");
    c.put_via(&p[0], "k", "from-1", &base).unwrap();
    c.put_via(&p[2], "k", "from-2", &base).unwrap();
    assert_eq!(c.get("k").unwrap().values(), vec!["from-1", "from-2"]);
}

/// Bug: the coordinator's counter restarts from the client's context, so a
/// write without a context gets `{coordinator: 1}`, every replica ignores
/// it as older than what they hold, and the client is told it succeeded.
#[test]
fn regression_blind_write_is_ignored_as_stale_but_reported_ok() {
    let mut c = cluster(Config::default());
    let w1 = c.put("k", "v1", &VClock::new()).unwrap();
    c.put("k", "v2", &w1.clock).unwrap();
    let blind = c.put("k", "v3", &VClock::new()).unwrap();
    assert!(blind.clock.get(&blind.coordinator) > 2);
    assert!(c.get("k").unwrap().values().contains(&"v3"));
}

/// Bug: a clock keeps one number per node, so of two clients that read the
/// same version and write through the same coordinator (the default) the
/// second replaces the first, and one update is lost.
#[test]
fn regression_same_context_same_coordinator_loses_one_update() {
    let mut c = cluster(Config::default());
    let base = c.put("cart", "milk", &VClock::new()).unwrap().clock;
    let eggs = c.put("cart", "milk,eggs", &base).unwrap();
    let bread = c.put("cart", "milk,bread", &base).unwrap();
    assert_eq!(eggs.coordinator, bread.coordinator);
    let r = c.get("cart").unwrap();
    assert_eq!(r.values(), vec!["milk,bread", "milk,eggs"]);
    // The answer to a write covers that write and what it had read, not the
    // sibling: going on from it does not replace what nobody has seen.
    c.put("cart", "milk,bread,jam", &bread.clock).unwrap();
    assert_eq!(
        c.get("cart").unwrap().values(),
        vec!["milk,bread,jam", "milk,eggs"]
    );
    let all = c.get("cart").unwrap().context;
    c.put("cart", "milk,eggs,bread,jam", &all).unwrap();
    assert_eq!(c.get("cart").unwrap().versions.len(), 1);
}

/// Bug: two clients create a key at the same time, neither with a context,
/// and the first value is gone.
#[test]
fn regression_two_first_writes_of_a_key_lose_one() {
    let mut c = cluster(Config::default());
    c.put("k", "from-1", &VClock::new()).unwrap();
    c.put("k", "from-2", &VClock::new()).unwrap();
    assert_eq!(c.get("k").unwrap().values(), vec!["from-1", "from-2"]);
}

/// Bug: a coordinator whose disk was replaced counts from 1 again, the
/// other replicas take its new write for an old one, and the client is told
/// it has three copies. Also when the replica that knows the old counter is
/// down at that moment.
#[test]
fn regression_wiped_coordinator_reuses_its_old_counters() {
    for knowing_replica_down in [false, true] {
        let mut c = cluster(Config::default());
        let p = c.preference_list("k");
        c.fail(&p[2]).unwrap();
        let w1 = c.put("k", "v1", &VClock::new()).unwrap();
        c.put("k", "v2", &w1.clock).unwrap();
        c.recover(&p[2]).unwrap(); // its hints are not delivered yet
        c.wipe(&p[0]).unwrap();
        if knowing_replica_down {
            c.fail(&p[1]).unwrap();
        }
        c.put("k", "v3", &VClock::new()).unwrap();
        c.recover(&p[1]).unwrap();
        c.handoff();
        c.anti_entropy_all();
        assert_eq!(c.get("k").unwrap().values(), vec!["v2", "v3"]);
    }
}

/// Bug: a counter from a client's context is used as sent. The largest one
/// wraps to 0 (or panics), and one that is merely too large hides every
/// later write.
#[test]
fn regression_context_with_an_impossible_counter_accepted() {
    let mut c = cluster(Config::default());
    let p = c.preference_list("k");
    c.put("k", "v1", &VClock::new()).unwrap();
    let context = |node: &str, n: u64| vc(&[(node, n)]);
    for bad in [
        context(&p[0], u64::MAX),
        context(&p[0], 2),
        context(&p[1], u64::MAX),
        context("nobody", 1),
        VClock::parse(&format!("{}~2:1", p[1])).unwrap(),
        VClock::parse(&format!("{}~1:1", p[1])).unwrap(), // it signs without "~1"
        VClock::parse(&format!("{}~x:1", p[1])).unwrap(),
    ] {
        let r = c.put("k", "bad", &bad);
        assert!(matches!(r, Err(KvError::BadContext(_))), "{bad}: {r:?}");
        assert!(matches!(c.delete("k", &bad), Err(KvError::BadContext(_))));
    }
    // The coordinator cannot know what another replica has written since.
    c.put("k", "v2", &context(&p[1], 7)).unwrap();
    assert_eq!(c.get("k").unwrap().values(), vec!["v1", "v2"]);
}

/// Bug: every write without a context adds a sibling for ever, and every
/// read and write of the key copies them all.
#[test]
fn regression_siblings_grow_without_a_limit() {
    let mut c = cluster(Config::default());
    for i in 0..MAX_SIBLINGS {
        c.put("k", &format!("v{i}"), &VClock::new()).unwrap();
    }
    assert_eq!(
        c.put("k", "one more", &VClock::new()),
        Err(KvError::TooManySiblings("k".into()))
    );
    let read = c.get("k").unwrap();
    assert_eq!(read.values().len(), MAX_SIBLINGS, "nothing was dropped");
    c.put("k", "merged", &read.context).unwrap();
    assert_eq!(c.get("k").unwrap().values(), vec!["merged"]);
}

/// Bug: a node name with a blank at its end is accepted, but the clock's
/// text form trims it, so after a flush the node no longer knows its own
/// counters.
#[test]
fn regression_node_name_that_a_clock_cannot_spell() {
    for bad in ["a ", " a", "a b", "a\n", "a~2", "a+1", "", "\u{e9}"] {
        assert!(
            Cluster::new(Config::default(), &["x", "y", "z", bad]).is_err(),
            "{bad:?}"
        );
        assert!(cluster(Config::default()).add_node(bad).is_err(), "{bad:?}");
    }
    assert!(Cluster::new(Config::default(), &["eu-1.n_1", "B", "c"]).is_ok());
}

/// Bug: with every replica of the key down the error names the cluster's W
/// instead of the level the request asked for.
#[test]
fn regression_quorum_error_names_the_wrong_level() {
    let mut c = cluster(Config::default());
    for n in c.preference_list("k") {
        c.fail(&n).unwrap();
    }
    for (level, needed) in [(Consistency::One, 1), (Consistency::All, 3)] {
        let want = Err(KvError::Quorum {
            op: "write",
            needed,
            got: 0,
        });
        assert_eq!(c.put_at("k", "v", &VClock::new(), level), want);
        assert_eq!(c.delete_at("k", &VClock::new(), level), want);
    }
}

/// Bug: the preference list takes the next N *points* instead of the next N
/// *physical nodes*, so with many virtual nodes a key gets two copies on
/// one machine.
#[test]
fn regression_preference_list_repeats_a_physical_node() {
    let r = Ring::with_nodes(256, &["a", "b", "c"]);
    for i in 0..1000 {
        let mut p = r.preference_list(&format!("k{i}"), 3);
        p.sort();
        assert_eq!(p, vec!["a", "b", "c"]);
    }
}

/// Bug: a key hashed past the last point on the ring finds no owner (or
/// panics) instead of wrapping around to the first point.
#[test]
fn regression_ring_lookup_does_not_wrap_around() {
    let r = Ring::with_nodes(4, &["a", "b", "c"]);
    let points = r.points();
    let last = points.last().unwrap().0;
    let key = (0..100_000)
        .map(|i| format!("w{i}"))
        .find(|k| Ring::key_point(k) > last)
        .expect("some key lands past the last point");
    assert_eq!(r.owner(&key).as_deref(), Some(points[0].1.as_str()));
    assert_eq!(r.preference_list(&key, 3).len(), 3);
}

/// Bug: a delete removes the key instead of writing a tombstone, so a
/// replica that missed the delete brings the value back through
/// anti-entropy.
#[test]
fn regression_deleted_key_resurrected_by_anti_entropy() {
    let mut c = cluster(Config {
        hinted_handoff: false,
        read_repair: false,
        ..Config::default()
    });
    let w = c.put("k", "v", &VClock::new()).unwrap();
    let p = c.preference_list("k");
    c.fail(&p[1]).unwrap();
    c.delete("k", &w.clock).unwrap();
    c.recover(&p[1]).unwrap();
    c.anti_entropy_all();
    for n in &p {
        assert!(
            c.node(n)
                .unwrap()
                .versions("k")
                .iter()
                .all(|v| v.value.is_none()),
            "{n} resurrected the value"
        );
    }
}

/// Bug: read repair copies "the winner" over each replica, so a replica
/// holding one sibling loses it when another replica holds the other.
#[test]
fn regression_read_repair_overwrites_a_sibling() {
    let mut c = cluster(Config {
        hinted_handoff: false,
        ..Config::default()
    });
    let p = c.preference_list("k");
    let base = c.put("k", "base", &VClock::new()).unwrap().clock;
    // Each sibling reaches a different replica.
    c.fail(&p[1]).unwrap();
    c.put_via(&p[0], "k", "x", &base).unwrap();
    c.recover(&p[1]).unwrap();
    c.fail(&p[0]).unwrap();
    c.put_via(&p[1], "k", "y", &base).unwrap();
    c.recover(&p[0]).unwrap();
    c.get("k").unwrap();
    for n in &p {
        let values: Vec<_> = c
            .node(n)
            .unwrap()
            .versions("k")
            .into_iter()
            .filter_map(|v| v.value)
            .collect();
        assert_eq!(values, vec!["x", "y"], "{n}");
    }
}

/// Bug: a hint delivered late overwrites a newer version the replica has
/// received since (by read repair or a later write).
#[test]
fn regression_late_hint_overwrites_newer_value() {
    let mut c = cluster(Config::default());
    let p = c.preference_list("k");
    c.fail(&p[0]).unwrap();
    let w1 = c.put("k", "old", &VClock::new()).unwrap();
    assert_eq!(w1.hinted.len(), 1);
    c.recover(&p[0]).unwrap();
    // Before the handoff runs, the replica gets the newer version.
    let w2 = c.put("k", "new", &w1.clock).unwrap();
    assert!(w2.written.contains(&p[0]));
    assert_eq!(c.handoff().len(), 1, "the hint is still handed off...");
    let held: Vec<_> = c
        .node(&p[0])
        .unwrap()
        .versions("k")
        .into_iter()
        .filter_map(|v| v.value)
        .collect();
    assert_eq!(held, vec!["new"], "...but ignored as older");
}

/// Bug: hints are dropped when their holder is down at handoff time (or
/// delivered twice when it comes back).
#[test]
fn regression_hint_lost_or_duplicated_when_holder_is_down() {
    let mut c = cluster(Config::default());
    let walk = c.ring().walk("k");
    c.fail(&walk[0]).unwrap();
    let w = c.put("k", "v", &VClock::new()).unwrap();
    let holder = w.hinted[0].0.clone();
    c.recover(&walk[0]).unwrap();
    c.fail(&holder).unwrap();
    assert!(c.handoff().is_empty(), "a down holder cannot deliver");
    c.recover(&holder).unwrap();
    assert_eq!(c.handoff().len(), 1);
    assert!(c.handoff().is_empty(), "never twice");
}

/// Bug: the stand-in for a down replica is picked from the preference list
/// itself, so one node stores the value twice and the "N copies" are fewer.
#[test]
fn regression_stand_in_chosen_among_the_replicas() {
    let mut c = cluster(Config::default());
    let p = c.preference_list("k");
    c.fail(&p[0]).unwrap();
    let w = c.put("k", "v", &VClock::new()).unwrap();
    let (holder, intended) = &w.hinted[0];
    assert_eq!(intended, &p[0]);
    assert!(
        !p.contains(holder),
        "stand-in {holder} is already a replica"
    );
}

/// Bug: a write that misses its quorum is reported as a success.
#[test]
fn regression_write_without_quorum_reported_ok() {
    let mut c = cluster(Config {
        w: 3,
        hinted_handoff: false,
        ..Config::default()
    });
    let p = c.preference_list("k");
    c.fail(&p[2]).unwrap();
    assert_eq!(
        c.put("k", "v", &VClock::new()),
        Err(KvError::Quorum {
            op: "write",
            needed: 3,
            got: 2
        })
    );
}

/// Bug: identical copies from several replicas are returned as siblings.
#[test]
fn regression_identical_replies_counted_as_siblings() {
    let mut c = cluster(Config {
        r: 3,
        ..Config::default()
    });
    c.put("k", "v", &VClock::new()).unwrap();
    let r = c.get("k").unwrap();
    assert_eq!(r.answered_by.len(), 3);
    assert_eq!(r.values(), vec!["v"]);
    let same = Versioned::new("v", vc(&[("a", 1)]));
    assert_eq!(reconcile(vec![same.clone(), same.clone(), same]).len(), 1);
}

/// Bug: a replayed or reordered old version replaces a newer one (no
/// causality check on store).
#[test]
fn regression_reordered_old_version_replaces_newer() {
    let mut n = Node::new("a");
    n.store("k", Versioned::new("new", vc(&[("a", 2)])));
    assert_eq!(
        n.store("k", Versioned::new("old", vc(&[("a", 1)]))),
        StoreOutcome::Ignored
    );
    assert_eq!(n.versions("k")[0].value.as_deref(), Some("new"));
}

/// Bug: the Merkle diff stops one level early or skips the right-most
/// child, so a difference in the last leaf is never found.
#[test]
fn regression_merkle_diff_misses_the_last_leaf() {
    let depth = 6;
    let last = (1 << depth) - 1;
    let key = (0..100_000)
        .map(|i| format!("m{i}"))
        .find(|k| MerkleTree::leaf_of(k, depth) == last)
        .unwrap();
    let base: Vec<(String, u64)> = (0..300)
        .map(|i| (format!("x{i}"), i))
        .chain([(key.clone(), 1)])
        .collect();
    let mut changed = base.clone();
    changed.last_mut().unwrap().1 = 2;
    let d = MerkleTree::build(depth, &base).diff(&MerkleTree::build(depth, &changed));
    assert_eq!(d.leaves, vec![last]);
}

/// Bug: anti-entropy compares keys the two nodes do not both replicate,
/// copying data onto nodes that should not hold it.
#[test]
fn regression_anti_entropy_copies_keys_to_non_replicas() {
    let mut c = cluster(Config::default());
    for i in 0..200 {
        c.put(&format!("k{i}"), "v", &VClock::new()).unwrap();
    }
    c.anti_entropy_all();
    for i in 0..200 {
        let k = format!("k{i}");
        let p = c.preference_list(&k);
        for n in c.nodes() {
            assert_eq!(
                !n.versions(&k).is_empty(),
                p.contains(&n.name().to_string()),
                "{k} on {}",
                n.name()
            );
        }
    }
}

/// Bug: a context naming the same node twice is accepted, and whichever
/// counter is parsed last silently wins.
#[test]
fn regression_context_with_duplicate_node_accepted() {
    assert!(VClock::parse("a:5,a:1").is_err());
}
