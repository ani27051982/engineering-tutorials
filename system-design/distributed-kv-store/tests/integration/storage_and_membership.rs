//! Long stories on the simulated cluster for the "Going deeper" parts:
//! process crashes with group commit and torn WAL records, deletes that
//! must survive an outage and compaction, membership changes under
//! failures, and routing by the failure detector instead of the truth.
//!
//! Author: Animesh Kumar Dubey

use crate::support::{replicas_agree, Seeded, NODES};
use kvstore::cluster::{Cluster, Config, Consistency};
use kvstore::engine::EngineConfig;
use kvstore::vclock::VClock;
use kvstore::wal::Damage;

fn keys(n: usize) -> Vec<String> {
    (0..n).map(|i| format!("key-{i:03}")).collect()
}

/// Group commit (fsync every 8 writes) and a crash: the node loses its
/// last unsynced writes, the WAL replay says so, and the other replicas
/// repair it through anti-entropy.
#[test]
fn crash_with_group_commit_is_repaired_by_the_other_replicas() {
    let mut c = Cluster::new(
        Config {
            read_repair: false,
            storage: EngineConfig {
                wal_sync_every: 8,
                memtable_bytes: 1 << 20,
                ..EngineConfig::default()
            },
            ..Config::default()
        },
        &NODES,
    )
    .unwrap();
    let ks = keys(100);
    for k in &ks {
        c.put(k, "v1", &VClock::new()).unwrap();
    }
    let held = c.node("c").unwrap().len();
    c.crash("c", 0).unwrap();
    c.recover("c").unwrap();
    let rec = c.node("c").unwrap().last_recovery().cloned().unwrap();
    let lost = held - c.node("c").unwrap().len();
    assert!(lost > 0 && lost < 8, "lost {lost} of {held}");
    assert_eq!(rec.replayed, c.node("c").unwrap().len());
    assert_eq!(rec.damage, None);
    let repaired: usize = c
        .anti_entropy_all()
        .iter()
        .map(|r| r.repaired_keys.len())
        .sum();
    assert_eq!(repaired, lost);
    assert!(ks.iter().all(|k| replicas_agree(&c, k)));
    assert_eq!(c.node("c").unwrap().len(), held);
}

/// The process dies halfway through writing a WAL record: recovery cuts
/// the torn record, and the next read repairs the replica.
#[test]
fn torn_wal_record_is_cut_and_read_repair_restores_the_write() {
    let mut c = Cluster::new(
        Config {
            storage: EngineConfig {
                wal_sync_every: 1_000,
                memtable_bytes: 1 << 20,
                ..EngineConfig::default()
            },
            ..Config::default()
        },
        &NODES,
    )
    .unwrap();
    let key = "user:7";
    let p = c.preference_list(key);
    // fsync only every 1,000 writes, so nothing p[2] holds is synced yet.
    let w = c.put(key, "v1", &VClock::new()).unwrap();
    c.crash(&p[2], 0).unwrap();
    c.recover(&p[2]).unwrap();
    // v1 was never synced on p[2] (fsync every 1,000 writes): lost there.
    assert!(c.node(&p[2]).unwrap().versions(key).is_empty());
    // Only the first 9 bytes of v2's record reach the disk: a torn write.
    c.put(key, "v2", &w.clock).unwrap();
    c.crash(&p[2], 9).unwrap();
    c.recover(&p[2]).unwrap();
    let rec = c.node(&p[2]).unwrap().last_recovery().cloned().unwrap();
    assert_eq!(
        (rec.replayed, rec.dropped_bytes, rec.damage),
        (0, 9, Some(Damage::Torn))
    );
    let r = c.get_at(key, Consistency::All).unwrap();
    assert_eq!(r.values(), vec!["v2"]);
    assert_eq!(r.repaired, vec![p[2].clone()]);
    assert!(replicas_agree(&c, key));
}

/// Deletes made while a replica is down survive the outage, a major
/// compaction inside the grace period and anti-entropy; after the grace
/// period compaction purges the tombstones everywhere and the live keys
/// are untouched.
#[test]
fn deletes_survive_an_outage_and_are_purged_after_the_grace_period() {
    let mut c = Cluster::new(
        Config {
            hinted_handoff: false,
            read_repair: false,
            storage: EngineConfig {
                gc_grace_ms: 60_000,
                ..EngineConfig::default()
            },
            ..Config::default()
        },
        &NODES,
    )
    .unwrap();
    let ks = keys(200);
    let mut ctx = Vec::new();
    for k in &ks {
        ctx.push(c.put(k, "v", &VClock::new()).unwrap().clock);
    }
    c.fail("d").unwrap();
    for (k, cl) in ks.iter().zip(&ctx).step_by(4) {
        c.delete(k, cl).unwrap();
    }
    c.advance(30_000);
    c.compact_all();
    c.recover("d").unwrap();
    c.anti_entropy_all();
    for (i, k) in ks.iter().enumerate() {
        let r = c.get_at(k, Consistency::All).unwrap();
        assert_eq!(r.found(), i % 4 != 0, "{k}: {:?}", r.values());
    }
    c.advance(60_000);
    c.compact_all();
    let purged: u64 = c
        .nodes()
        .map(|n| n.engine().stats().tombstones_purged)
        .sum();
    assert_eq!(purged, 50 * 3, "every replica purged every tombstone");
    for (i, k) in ks.iter().enumerate() {
        let r = c.get_at(k, Consistency::All).unwrap();
        assert_eq!(r.found(), i % 4 != 0, "{k}");
        if i % 4 == 0 {
            assert!(r.versions.is_empty(), "{k}: tombstone should be gone");
        }
    }
}

/// A seeded mix of writes while a node joins and another leaves, both with
/// a third node crashed: every acknowledged write is readable at ALL at the
/// end.
#[test]
fn membership_changes_under_failures_keep_every_acknowledged_write() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    let mut rng = Seeded::new(99);
    let ks = keys(150);
    let mut latest: Vec<Option<(String, VClock)>> = vec![None; ks.len()];
    let mut step = |c: &mut Cluster, rng: &mut Seeded, round: usize| {
        for _ in 0..100 {
            let i = rng.below(ks.len() as u64) as usize;
            let ctx = c.get(&ks[i]).map(|r| r.context).unwrap_or_default();
            let v = format!("r{round}-{}", rng.below(1_000_000));
            if let Ok(w) = c.put(&ks[i], &v, &ctx) {
                latest[i] = Some((v, w.clock));
            }
        }
    };
    step(&mut c, &mut rng, 0);
    c.crash("c", 0).unwrap();
    step(&mut c, &mut rng, 1);
    c.add_node("f").unwrap();
    step(&mut c, &mut rng, 2);
    c.remove_node("a").unwrap();
    step(&mut c, &mut rng, 3);
    c.recover("c").unwrap();
    step(&mut c, &mut rng, 4);
    c.handoff();
    c.anti_entropy_all();
    for (k, l) in ks.iter().zip(&latest) {
        if let Some((v, _)) = l {
            assert_eq!(
                c.get_at(k, Consistency::All).unwrap().values(),
                vec![v.as_str()],
                "{k}"
            );
        }
        assert!(replicas_agree(&c, k), "{k}");
    }
}

/// Routing by the failure detector: before a crashed node is suspected,
/// its copies are lost (and W counts only real acknowledgements); once it
/// is suspected, stand-ins keep hints; after it is trusted again, handoff
/// and anti-entropy make every replica whole.
#[test]
fn failure_detector_verdict_drives_hints_and_repair() {
    let mut c = Cluster::new(Config::default(), &NODES).unwrap();
    c.use_failure_detector(true);
    let on_b: Vec<String> = keys(300)
        .into_iter()
        .filter(|k| c.preference_list(k).contains(&"b".to_string()))
        .take(40)
        .collect();
    c.fail("b").unwrap();
    let mut lost = 0;
    for k in &on_b[..20] {
        lost += c.put(k, "early", &VClock::new()).unwrap().missed.len();
    }
    assert_eq!(lost, 20, "not yet suspected: every copy for b is lost");
    c.set_suspected("b", true).unwrap();
    let mut hinted = 0;
    for k in &on_b[20..] {
        hinted += c.put(k, "late", &VClock::new()).unwrap().hinted.len();
    }
    assert_eq!(hinted, 20);
    c.recover("b").unwrap();
    assert!(c.handoff().is_empty(), "still suspected: no handoff yet");
    c.set_suspected("b", false).unwrap();
    assert_eq!(c.handoff().len(), 20);
    let repaired: usize = c
        .anti_entropy_all()
        .iter()
        .map(|r| r.repaired_keys.len())
        .sum();
    assert_eq!(repaired, 20);
    assert!(on_b.iter().all(|k| replicas_agree(&c, k)));
}
