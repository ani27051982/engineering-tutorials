//! Named bug regressions for the "Going deeper" parts: the storage engine,
//! per-request consistency, failure detection and membership changes.
//! Each test name says the bug.
//!
//! Author: Animesh Kumar Dubey

use kvstore::cluster::{Cluster, Config, Consistency, KvError};
use kvstore::engine::{Compaction, Engine, EngineConfig};
use kvstore::failure::{evaluate, PhiAccrual, TimeoutDetector};
use kvstore::node::Versioned;
use kvstore::vclock::VClock;
use kvstore::wal::{frame, Damage, HEADER_BYTES};

const NODES: [&str; 5] = ["a", "b", "c", "d", "e"];

fn val(s: &str, n: u64) -> Vec<Versioned> {
    vec![Versioned::new(s, VClock::from_entries(&[("a", n)]))]
}

fn roomy() -> EngineConfig {
    EngineConfig {
        memtable_bytes: 1 << 20,
        ..EngineConfig::default()
    }
}

/// Bug: replay trusts the length prefix, so a record cut short by a crash
/// is decoded from whatever bytes are there (or panics), at every possible
/// cut point.
#[test]
fn regression_torn_wal_record_applied_as_garbage() {
    let probe = kvstore::codec::Entry {
        key: "k3".into(),
        seq: 2,
        written_ms: 0,
        versions: val("v3", 3),
    };
    let len = frame(&probe).len();
    for cut in 1..len {
        let mut e = Engine::new(roomy());
        e.put("k1", val("v1", 1));
        e.put("k2", val("v2", 2));
        e.crash_during_put("k3", val("v3", 3), cut);
        let r = e.recover();
        assert_eq!(r.replayed, 2, "cut at {cut}");
        assert_eq!(r.dropped_bytes, cut);
        assert_eq!(r.damage, Some(Damage::Torn));
        assert_eq!(e.get("k3"), None);
        assert_eq!(e.get("k2"), Some(val("v2", 2)));
    }
}

/// Bug: no checksum, so a flipped bit in a complete record is replayed as
/// a different value.
#[test]
fn regression_corrupt_wal_record_replayed_without_checksum() {
    let mut e = Engine::new(roomy());
    e.put("k1", val("v1", 1));
    let first = e.wal_bytes();
    e.put("k2", val("v2", 2));
    e.wal_mut().flip_bit(first + HEADER_BYTES + 4);
    e.crash(0);
    let r = e.recover();
    assert_eq!(r.damage, Some(Damage::Checksum));
    assert_eq!(r.replayed, 1);
    assert_eq!(e.get("k2"), None);
}

/// Bug: recovery replays the good prefix but leaves the torn tail in the
/// log, so the next record is appended after garbage and is lost at the
/// next restart.
#[test]
fn regression_write_after_torn_tail_lost_at_next_restart() {
    let mut e = Engine::new(roomy());
    e.put("k1", val("v1", 1));
    e.crash_during_put("k2", val("v2", 2), 7);
    e.recover();
    e.put("k3", val("v3", 3));
    e.crash(0);
    let r = e.recover();
    assert_eq!(r.damage, None);
    assert_eq!(e.get("k3"), Some(val("v3", 3)));
}

/// Bug: the in-memory sequence counter restarts at 0 after a crash, so a
/// new write gets a lower sequence number than an older value already in
/// an SSTable and reads keep returning the old value.
#[test]
fn regression_sequence_counter_reset_after_crash_recovery() {
    for c in [
        Compaction::SIZE_TIERED,
        Compaction::Leveled {
            l0_trigger: 4,
            base_bytes: 4096,
            fanout: 4,
            table_bytes: 1024,
        },
    ] {
        let mut e = Engine::new(EngineConfig {
            compaction: c,
            ..roomy()
        });
        e.put("k", val("old", 1));
        e.flush();
        e.crash(0);
        e.recover();
        e.put("k", val("new", 2));
        assert_eq!(e.get("k"), Some(val("new", 2)), "{}", c.name());
        e.flush();
        e.major_compact();
        assert_eq!(e.get("k"), Some(val("new", 2)), "{}", c.name());
    }
}

/// Bug: compaction drops an expired tombstone while a table it is not
/// merging still holds an older value, and the value comes back.
#[test]
fn regression_expired_tombstone_dropped_while_older_value_in_other_sstable() {
    // Size-tiered: the old value sits in a big table, the tombstone in
    // small ones that get merged on their own.
    let mut e = Engine::new(EngineConfig {
        memtable_bytes: 256,
        gc_grace_ms: 10,
        ..EngineConfig::default()
    });
    e.put("victim", val("old", 1));
    for i in 0..400u64 {
        e.put(&format!("fill{i:04}"), val("x", i + 2));
    }
    e.flush();
    e.put(
        "victim",
        vec![Versioned::tombstone(VClock::from_entries(&[("a", 999)]))],
    );
    for i in 0..200u64 {
        e.set_now(100 + i);
        e.put(&format!("late{i:04}"), val("y", 1_000 + i));
    }
    e.flush();
    e.set_now(10_000);
    for i in 0..200u64 {
        e.put(&format!("later{i:04}"), val("z", 2_000 + i));
    }
    e.flush();
    let v = e.get("victim").unwrap_or_default();
    assert!(
        v.iter().all(|x| x.value.is_none()),
        "the deleted value came back: {v:?}"
    );
    e.major_compact();
    assert_eq!(e.get("victim"), None, "a full merge may drop it");
}

/// Bug: the grace period is shorter than an outage, so the tombstone is
/// purged on the replicas that saw the delete before the one that missed
/// it is repaired, and anti-entropy copies the deleted value back. With a
/// grace period longer than the outage the key stays deleted.
#[test]
fn regression_tombstone_purged_before_repair_resurrects_the_key() {
    let run = |grace_ms: u64| {
        let mut c = Cluster::new(
            Config {
                hinted_handoff: false,
                read_repair: false,
                storage: EngineConfig {
                    gc_grace_ms: grace_ms,
                    ..EngineConfig::default()
                },
                ..Config::default()
            },
            &NODES,
        )
        .unwrap();
        let w = c.put("k", "v", &VClock::new()).unwrap();
        let p = c.preference_list("k");
        c.fail(&p[2]).unwrap();
        c.delete("k", &w.clock).unwrap();
        c.advance(5_000); // the outage lasts 5 s
        c.compact_all();
        c.recover(&p[2]).unwrap();
        c.anti_entropy_all();
        c.get_at("k", Consistency::All).unwrap().values().len()
    };
    assert_eq!(
        run(60_000),
        0,
        "grace longer than the outage: stays deleted"
    );
    assert_eq!(run(1_000), 1, "the hazard the grace period exists for");
}

/// Bug: a write counts an acknowledgement for a replica it merely sent
/// the copy to, so while a crashed node is not yet suspected W = ALL
/// "succeeds" and the client believes three copies exist.
#[test]
fn regression_write_to_unsuspected_down_node_counted_as_ack() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    c.use_failure_detector(true);
    let p = c.preference_list("k");
    c.fail(&p[1]).unwrap();
    assert!(c
        .put_at("k", "v", &VClock::new(), Consistency::All)
        .is_err());
    let w = c
        .put_at("k", "v", &VClock::new(), Consistency::Quorum)
        .unwrap();
    assert_eq!(w.acks, 2);
    assert_eq!(w.missed, vec![p[1].clone()]);
}

/// Bug: ONE/ONE presented as "eventually consistent but fine": a read
/// right after an acknowledged write returns the previous value when the
/// write's other copies are still in flight. QUORUM/QUORUM cannot.
#[test]
fn regression_one_one_reads_stale_after_acknowledged_write() {
    let stale = |r: Consistency, w: Consistency| {
        let mut c = Cluster::new(
            Config {
                read_repair: false,
                ..Config::default()
            },
            &NODES,
        )
        .unwrap();
        let p = c.preference_list("k");
        let v1 = c
            .put_at("k", "v1", &VClock::new(), Consistency::All)
            .unwrap();
        let pw = c.prepare_write(&p[0], "k", Some("v2"), &v1.clock).unwrap();
        for t in pw.targets.iter().rev().take(w.replicas(3)) {
            c.deliver("k", t, &pw.version);
        }
        !c.get_at("k", r).unwrap().values().contains(&"v2")
    };
    assert!(stale(Consistency::One, Consistency::One));
    assert!(!stale(Consistency::Quorum, Consistency::Quorum));
}

/// Bug: a fixed short timeout used as the failure detector, so one GC
/// pause marks a healthy node down (and its writes go to hints).
#[test]
fn regression_gc_pause_marks_live_node_down() {
    let beats: Vec<u64> = (0..60u64)
        .map(|i| i * 100)
        .filter(|t| !(2_100..2_700).contains(t))
        .collect();
    let timeout = evaluate(&mut TimeoutDetector::new(300), &beats, 6_000, 9_000);
    let phi = evaluate(&mut PhiAccrual::cassandra(100), &beats, 6_000, 9_000);
    assert_eq!(
        timeout.false_suspicions, 1,
        "the bug, kept as a demonstration"
    );
    assert_eq!(phi.false_suspicions, 0);
    assert!(phi.detection_ms.is_some());
}

/// Bug: a joining node is put on the ring before its data is streamed (or
/// old replicas drop keys before the new one has them), so reads in
/// between miss acknowledged data.
#[test]
fn regression_keys_lost_when_a_node_joins_or_leaves() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    let keys: Vec<String> = (0..300).map(|i| format!("key-{i:03}")).collect();
    for k in &keys {
        c.put(k, "v", &VClock::new()).unwrap();
    }
    c.add_node("f").unwrap();
    c.remove_node("a").unwrap();
    for k in &keys {
        let r = c.get_at(k, Consistency::All).unwrap();
        assert_eq!(r.values(), vec!["v"], "{k}");
        for n in c.preference_list(k) {
            assert!(
                !c.node(&n).unwrap().versions(k).is_empty(),
                "{k} missing on {n}"
            );
        }
    }
    let copies: usize = c.nodes().map(|n| n.len()).sum();
    assert_eq!(copies, 3 * keys.len(), "no copies left on non-replicas");
}

/// Bug: hints held by a decommissioned node are dropped with it, losing
/// writes acknowledged while the target replica was down.
#[test]
fn regression_hints_lost_when_their_holder_is_removed() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    let walk = c.ring().walk("k");
    c.fail(&walk[1]).unwrap();
    let w = c.put("k", "v", &VClock::new()).unwrap();
    let (holder, target) = w.hinted[0].clone();
    assert_eq!(target, walk[1]);
    c.recover(&walk[1]).unwrap();
    c.remove_node(&holder).unwrap();
    c.handoff();
    assert!(!c.node(&target).unwrap().versions("k").is_empty());
}

/// Bug: one replica's compaction has purged a tombstone that the others
/// still hold; as coordinator it then counts from 1 again, and the others
/// ignore the new write as older than the delete.
#[test]
fn regression_counter_restarts_after_the_tombstone_is_purged() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    let p = c.preference_list("k");
    let w = c.put("k", "old", &VClock::new()).unwrap();
    c.delete("k", &w.clock).unwrap();
    c.advance(c.config().storage.gc_grace_ms);
    c.compact(&p[0]).unwrap();
    assert!(c.node(&p[0]).unwrap().versions("k").is_empty(), "purged");
    assert_eq!(c.node(&p[1]).unwrap().versions("k").len(), 1);
    c.put("k", "new", &VClock::new()).unwrap();
    assert_eq!(c.get("k").unwrap().values(), vec!["new"]);
}

/// Bug: the same after a crash with group commit: the coordinator has lost
/// the end of its log, but the other replicas have not.
#[test]
fn regression_counter_reused_after_group_commit_lost_the_write() {
    let mut c = Cluster::new(
        Config {
            read_repair: false,
            storage: EngineConfig {
                wal_sync_every: 100,
                ..roomy()
            },
            ..Config::default()
        },
        &NODES,
    )
    .unwrap();
    let p = c.preference_list("k");
    c.put("k", "v1", &VClock::new()).unwrap();
    c.crash(&p[0], 0).unwrap();
    c.recover(&p[0]).unwrap();
    c.put("k", "v2", &VClock::new()).unwrap();
    assert_eq!(
        c.get_at("k", Consistency::All).unwrap().values(),
        vec!["v1", "v2"]
    );
}

/// Bug: a coordinator that the failure detector suspects sends its own copy
/// to a stand-in, so it does not know its own last counter and gives it to
/// the next write as well.
#[test]
fn regression_suspected_coordinator_keeps_no_copy_of_its_write() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    c.use_failure_detector(true);
    let p = c.preference_list("k");
    c.set_suspected(&p[1], true).unwrap();
    for v in ["v1", "v2"] {
        let w = c.put_via(&p[1], "k", v, &VClock::new()).unwrap();
        assert!(w.written.contains(&p[1]), "{w:?}");
    }
    assert_eq!(c.get("k").unwrap().values(), vec!["v1", "v2"]);
}

/// A cluster and a key whose first replica stops being one when `f` joins.
fn key_that_moves(cfg: Config) -> (Cluster, String, String) {
    let c = Cluster::new(cfg, &NODES).unwrap();
    let mut after = c.clone();
    after.add_node("f").unwrap();
    let (key, moved) = (0..)
        .map(|i| format!("key-{i}"))
        .find_map(|k| {
            let first = c.preference_list(&k)[2].clone();
            (!after.preference_list(&k).contains(&first)).then_some((k, first))
        })
        .expect("some key moves");
    (c, key, moved)
}

/// Bug: a node joins while a replica is down; the replica could not be a
/// source of the streaming, but is told to drop the keys that moved away,
/// and with them the only copy of an acknowledged write.
#[test]
fn regression_join_drops_the_only_copy_on_a_down_node() {
    let (mut c, key, moved) = key_that_moves(Config {
        hinted_handoff: false,
        w: 1,
        ..Config::default()
    });
    let p = c.preference_list(&key);
    c.fail(&p[0]).unwrap();
    c.fail(&p[1]).unwrap();
    assert_eq!(
        c.put(&key, "v", &VClock::new()).unwrap().written,
        vec![moved.clone()]
    );
    c.fail(&moved).unwrap();
    c.recover(&p[0]).unwrap();
    c.recover(&p[1]).unwrap();
    c.add_node("f").unwrap();
    c.recover(&moved).unwrap();
    let passed_on = c.handoff();
    assert!(passed_on.iter().all(|d| d.from == moved && d.key == key));
    assert_eq!(passed_on.len(), 3);
    for n in c.preference_list(&key) {
        assert_eq!(c.node(&n).unwrap().versions(&key).len(), 1, "{n}");
    }
    assert!(c.node(&moved).unwrap().versions(&key).is_empty());
    assert!(c.handoff().is_empty(), "once");
}

/// Bug: a membership change writes to a node that has crashed and not
/// restarted; the flush that follows drops its write-ahead log, which still
/// holds acknowledged writes.
#[test]
fn regression_membership_change_empties_a_crashed_nodes_log() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    let keys: Vec<String> = (0..60).map(|i| format!("key-{i:02}")).collect();
    for k in &keys {
        c.put(k, "v", &VClock::new()).unwrap();
    }
    let log = c.node("c").unwrap().engine().wal_bytes();
    assert!(log > 0);
    c.crash("c", 0).unwrap();
    c.remove_node("a").unwrap();
    c.add_node("f").unwrap();
    assert_eq!(c.node("c").unwrap().engine().wal_bytes(), log);
    c.recover("c").unwrap();
    assert!(c.node("c").unwrap().last_recovery().unwrap().replayed > 0);
    c.handoff();
    for k in &keys {
        for n in c.nodes() {
            let home = c.preference_list(k).contains(&n.name().to_string());
            assert_eq!(!n.versions(k).is_empty(), home, "{k} on {}", n.name());
        }
    }
}

/// Bug: a hint waits for a node that a membership change has relieved of
/// the key: it is delivered to a node that nobody asks, or, if the node is
/// gone, lost.
#[test]
fn regression_hint_for_a_node_that_no_longer_has_the_key() {
    let (mut c, key, moved) = key_that_moves(Config::default());
    c.fail(&moved).unwrap();
    let w = c.put(&key, "v", &VClock::new()).unwrap();
    assert_eq!(w.hinted[0].1, moved);
    c.add_node("f").unwrap();
    assert_eq!(c.nodes().map(|n| n.hints().len()).sum::<usize>(), 0);
    c.recover(&moved).unwrap();
    c.handoff();
    assert!(c.node(&moved).unwrap().versions(&key).is_empty());
    for n in c.preference_list(&key) {
        assert_eq!(c.node(&n).unwrap().versions(&key).len(), 1, "{n}");
    }
}

/// Bug: a node that is down is removed, and what only it held is gone
/// without a word; or so many are down that its keys find no new home.
#[test]
fn regression_down_node_removed_with_its_data() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    c.fail("b").unwrap();
    assert_eq!(c.remove_node("b"), Err(KvError::NodeDown("b".into())));
    c.recover("b").unwrap();
    for n in ["a", "c", "d"] {
        c.fail(n).unwrap();
    }
    let too_few = KvError::Quorum {
        op: "write",
        needed: 2,
        got: 1,
    };
    assert_eq!(c.remove_node("b"), Err(too_few));
    c.recover("a").unwrap();
    assert!(c.remove_node("b").is_ok());
}

/// Bug: a name that is used again starts counting at 1 like the first node
/// of that name, whose writes the other replicas still hold.
#[test]
fn regression_node_name_used_again_repeats_its_counters() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    let p = c.preference_list("k");
    c.put("k", "v1", &VClock::new()).unwrap();
    c.remove_node(&p[0]).unwrap();
    for n in c.preference_list("k") {
        c.fail(&n).unwrap(); // nobody can stream k to the new node
    }
    c.add_node(&p[0]).unwrap();
    assert_eq!(c.preference_list("k"), p);
    let _ = c.put("k", "v2", &VClock::new());
    for n in NODES {
        c.recover(n).unwrap();
    }
    c.handoff();
    c.anti_entropy_all();
    assert_eq!(c.get("k").unwrap().values(), vec!["v1", "v2"]);
}

/// Bug: a huge `keep_unsynced` overflows, and the crash cuts the last
/// *synced* record in two (or panics halfway).
#[test]
fn regression_crash_that_keeps_everything_tears_a_synced_record() {
    let mut e = Engine::new(roomy());
    e.put("k", val("v", 1));
    e.crash(usize::MAX);
    let r = e.recover();
    assert_eq!((r.replayed, r.damage), (1, None));
}

/// Bug: a replaced disk sets the node's clock back to 0, so a delete that
/// reaches it next looks old enough to be purged at once.
#[test]
fn regression_wiped_node_purges_fresh_tombstones() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    let p = c.preference_list("k");
    let w = c.put("k", "v", &VClock::new()).unwrap();
    c.advance(2 * c.config().storage.gc_grace_ms);
    c.wipe(&p[0]).unwrap();
    c.delete("k", &w.clock).unwrap();
    c.advance(1);
    c.compact_all();
    for n in &p {
        assert_eq!(c.node(n).unwrap().versions("k").len(), 1, "{n}");
    }
}
