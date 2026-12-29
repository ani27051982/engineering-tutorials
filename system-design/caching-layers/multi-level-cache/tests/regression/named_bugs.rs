//! One test per bug that is easy to reintroduce. Each name says the bug.
//!
//! Author: Animesh Kumar Dubey

use multi_level_cache::coalesce::SingleFlight;
use multi_level_cache::fleet::{Fleet, FleetConfig};
use multi_level_cache::http::Request;
use multi_level_cache::l1::{L1Config, NearCache, Policy, PutOutcome};
use multi_level_cache::l2::{L2Cluster, L2Config, Ring};
use multi_level_cache::mattson::{lru_hits, stack_distances};
use multi_level_cache::server::{default_fleet, CacheService};
use multi_level_cache::sketch::FrequencySketch;
use std::collections::BTreeSet;
use std::sync::{mpsc, Arc};
use std::thread;
use std::time::Duration;

fn l1() -> NearCache<u32> {
    NearCache::new(L1Config::default())
}

fn wait_until(done: impl Fn() -> bool) {
    for _ in 0..30_000 {
        if done() {
            return;
        }
        thread::sleep(Duration::from_millis(1));
    }
    panic!("condition never held");
}

fn l2(cfg: L2Config) -> L2Cluster<u32> {
    L2Cluster::new(L2Config {
        nodes: 3,
        capacity_per_node: 1_000,
        replicas: 2,
        ..cfg
    })
}

/// Bug: a reader fetches version 1, a write and its invalidation arrive,
/// then the reader stores version 1 in L1: the old value is served until
/// the TTL. The invalidation must leave a floor that refuses the late fill.
#[test]
fn regression_stale_populate_overwrites_newer_value() {
    let mut c = l1();
    assert!(c.get(5, 0).is_none());
    c.invalidate(5, 2, 1_000);
    assert_eq!(c.put(5, 1, Some(1), 4, 2_000), PutOutcome::RejectedOlder);
    assert!(
        c.get(5, 3_000).is_none(),
        "a miss, so the next read fetches version 2"
    );
    assert_eq!(c.put(5, 2, Some(2), 4, 4_000), PutOutcome::Stored);
}

/// Bug: L2 fills with a plain SET, so a slow database read of version 1
/// lands after the writer set version 2, and every instance reads version
/// 1 until the L2 TTL (minutes).
#[test]
fn regression_l2_populate_without_version_check_resurrects_old_value() {
    let mut c = l2(L2Config::default());
    c.set(5, 2, Some(2), 4, 1_000);
    let w = c.set(5, 1, Some(1), 4, 2_000);
    assert_eq!((w.stored, w.rejected_older), (0, 2));
    assert_eq!(c.get(5, 3_000).found.map(|(v, _)| v), Some(2));
}

/// Bug: invalidations are applied by key only, so a delayed message for
/// version 2 evicts the version 3 the instance already refetched (one
/// extra miss each time, and with a slow fill it can let version 2 back
/// in).
#[test]
fn regression_reordered_invalidation_evicts_newer_entry() {
    let mut c = l1();
    c.put(5, 3, Some(3), 4, 0);
    assert!(!c.invalidate(5, 2, 1_000));
    assert_eq!(c.get(5, 2_000).map(|(v, _)| v), Some(3));
    assert_eq!(c.stats().invalidations_ignored, 1);
}

/// Bug: writes only delete positive entries, so a "not found" entry cached
/// before an item was created hides it until the negative TTL.
#[test]
fn regression_negative_entry_hides_created_item() {
    let f: Fleet<String> = Fleet::new(
        FleetConfig {
            catalog: 10,
            ..FleetConfig::default()
        },
        |id| id.to_string(),
    );
    for i in 0..4 {
        assert!(f.read(i, 50, 0).value.is_none());
    }
    f.write(0, 50, "made".into(), 1_000);
    for i in 0..4 {
        assert_eq!(
            f.read(i, 50, 2_000).value.as_deref(),
            Some("made"),
            "instance {i}"
        );
    }
}

/// Bug: every entry gets exactly the TTL, so keys loaded together (a cold
/// start, a deploy, a bulk import) expire in the same second and their
/// reloads hit the database at once.
#[test]
fn regression_ttl_without_jitter_expires_together() {
    assert!(L1Config::default().jitter > 0.0);
    assert!(L2Config::default().jitter > 0.0);
    let mut c: NearCache<u32> = NearCache::new(L1Config {
        capacity: 2_000,
        ..L1Config::default()
    });
    for k in 0..1_000 {
        c.put(k, 1, Some(1), 4, 0);
    }
    let seconds: BTreeSet<u64> = (0..1_000)
        .map(|k| c.peek(k).unwrap().expires_us / 1_000_000)
        .collect();
    assert!(seconds.len() >= 2, "expiries spread over {seconds:?}");
    let ms: BTreeSet<u64> = (0..1_000)
        .map(|k| c.peek(k).unwrap().expires_us / 1_000)
        .collect();
    assert!(
        ms.len() > 500,
        "about one key per millisecond, not one spike"
    );
}

/// Bug: the coalescing leader panics, the flight is never removed and
/// never completed, and every later reader of that key waits forever.
#[test]
fn regression_singleflight_waiters_hang_when_the_leader_panics() {
    let sf: Arc<SingleFlight<u64>> = Arc::new(SingleFlight::new());
    let go = Arc::new(std::sync::Barrier::new(2));
    let leader = {
        let (sf, go) = (sf.clone(), go.clone());
        thread::spawn(move || {
            let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                sf.run(9, || {
                    go.wait();
                    // Wait until the second caller is waiting on us.
                    while sf.waiting() == 0 {
                        thread::sleep(Duration::from_millis(1));
                    }
                    panic!("database driver panicked");
                })
            }));
        })
    };
    go.wait();
    let waiter = {
        let sf = sf.clone();
        thread::spawn(move || sf.run(9, || 42))
    };
    leader.join().unwrap();
    let (v, shared) = waiter.join().unwrap();
    assert_eq!(
        (v, shared),
        (42, false),
        "the waiter retried as the new leader"
    );
    assert_eq!(sf.in_flight(), 0);
    assert_eq!(sf.run(9, || 7), (7, false), "later callers are not stuck");
}

/// Bug: an instance goes back in time. A fetch that read version 1 before a
/// write is still running when the write's invalidation reaches the
/// instance. The next reader misses L1, joins that old fetch and returns
/// version 1, even if it had already read version 2 there.
#[test]
fn regression_reader_joins_a_fetch_from_before_the_write() {
    // Another instance's write (seen through the bus), and the reading
    // instance's own write.
    for writer in [0, 1] {
        let f: Arc<Fleet<String>> = Arc::new(Fleet::new(
            FleetConfig {
                catalog: 20,
                // No local write-through: the reader below must miss L1.
                local_write_through: false,
                ..FleetConfig::default()
            },
            |id| format!("item-{id} v1"),
        ));
        let started = Arc::new(std::sync::Barrier::new(2));
        let (release, released) = mpsc::channel::<()>();
        let old_fetch = {
            let (f, started) = (f.clone(), started.clone());
            thread::spawn(move || {
                f.flights(1).run(7, || {
                    let old = f.read(2, 7, 0);
                    started.wait();
                    // Still running until released, or until a reader joins
                    // (so this test fails instead of hanging).
                    while released.try_recv().is_err() && f.flights(1).waiting() == 0 {
                        thread::sleep(Duration::from_millis(1));
                    }
                    old
                })
            })
        };
        started.wait();
        assert_eq!(f.write(writer, 7, "item-7 v2".into(), 0), (2, 0));
        let r = f.read(1, 7, 0);
        assert_eq!(
            (r.version, r.coalesced),
            (2, false),
            "writer {writer}: it must not join the fetch that started before the write"
        );
        let _ = release.send(());
        let (old, _) = old_fetch.join().unwrap();
        assert_eq!(old.version, 1, "the old fetch still answers its own reader");
        assert_eq!(f.read(1, 7, 0).version, 2);
        assert_eq!(f.flights(1).in_flight(), 0);
    }
}

/// Bug: an L2 node that was down comes back with the data it had, and
/// serves the version from before the outage (a write went to the other
/// copy while it was away).
#[test]
fn regression_l2_node_rejoins_with_stale_data() {
    let mut c = l2(L2Config::default());
    c.set(5, 1, Some(1), 4, 0);
    let owners = c.ring().owners(5, 2);
    let primary = owners[0];
    c.fail(primary, 1_000);
    // After detection the write goes to the live owners.
    c.set(5, 2, Some(2), 4, 1_000_000);
    c.recover(primary, 1_500_000);
    assert!(c.peek(primary, 5).is_none(), "it rejoined empty");
    assert_eq!(c.get(5, 2_000_000).found.map(|(v, _)| v), Some(2));
}

/// Bug: while an owner is down, the next node on the ring takes its writes.
/// When the owner is back the stand-in gets no more writes, but keeps its
/// copy, and in a second outage serves that old version to every instance
/// for the rest of the L2 TTL.
#[test]
fn regression_l2_stand_in_serves_an_old_version_in_the_next_outage() {
    const S: u64 = 1_000_000;
    for replicas in [1, 2] {
        let mut c: L2Cluster<u32> = L2Cluster::new(L2Config {
            nodes: 4,
            capacity_per_node: 1_000,
            replicas,
            ..L2Config::default()
        });
        let owners = c.ring().owners(5, replicas);
        let stand_in = c.ring().owners(5, replicas + 1)[replicas];
        c.fail(owners[0], 0);
        c.set(5, 1, Some(1), 4, S);
        assert!(c.peek(stand_in, 5).is_some(), "it takes over");
        c.recover(owners[0], 2 * S);
        assert!(c.peek(stand_in, 5).is_none(), "not an owner any more");
        c.set(5, 2, Some(2), 4, 3 * S);
        for &o in &owners {
            c.fail(o, 4 * S);
        }
        assert_eq!(
            c.get(5, 5 * S).found,
            None,
            "{replicas} copies: a miss reads version 2 from the database"
        );
    }
    // The same when a node joins the ring: the old owner keeps nothing.
    let mut c = l2(L2Config {
        replicas: 1,
        ..L2Config::default()
    });
    for k in 0..500 {
        c.set(k, 1, Some(1), 4, 0);
    }
    c.add_node(S);
    for k in 0..500 {
        let owners = c.live_owners(k, S);
        for n in 0..c.node_count() {
            assert!(owners.contains(&n) || c.peek(n, k).is_none(), "key {k}");
        }
    }
}

/// Bug: read repair stores the copy with a new, full TTL, so an entry
/// lives for as long as its two copies keep repairing each other.
#[test]
fn regression_read_repair_renews_the_ttl() {
    let mut c = l2(L2Config {
        jitter: 0.0,
        ..L2Config::default()
    });
    c.set(5, 1, Some(1), 4, 0);
    let owners = c.live_owners(5, 0);
    let expires = c.peek(owners[1], 5).unwrap().expires_us;
    // The first owner loses the key (here with everything else it had).
    c.fail(owners[0], 1_000);
    c.recover(owners[0], 2_000);
    c.get(5, expires - 1);
    assert_eq!(
        c.peek(owners[0], 5).map(|e| e.expires_us),
        Some(expires),
        "the repaired copy expires with the one it came from"
    );
    assert_eq!(c.get(5, expires).found, None);
}

/// Bug: the floor goes when version 2 is stored (and the writer never gets
/// one). A few new keys push version 2 out of the W-TinyLFU window, a slow
/// fetch of version 1 ends, and the instance goes back in time.
#[test]
fn regression_late_fill_after_an_eviction_goes_back_in_time() {
    for policy in [Policy::Lru, Policy::Slru, Policy::WTinyLfu] {
        // Instance 1 hears of the write; instance 0 is the writer.
        for inst in [1, 0] {
            let f: Fleet<String> = Fleet::new(
                FleetConfig {
                    l1: Some(L1Config {
                        capacity: 100,
                        policy,
                        ..L1Config::default()
                    }),
                    ..FleetConfig::default()
                },
                |id| format!("{id} v1"),
            );
            // A full cache of keys read often: W-TinyLFU keeps them and lets
            // go of a new key as soon as it leaves the window.
            for _ in 0..4 {
                for k in 100..200 {
                    f.read(inst, k, 0);
                }
            }
            f.write(0, 5, "5 v2".into(), 1_000);
            if inst == 1 {
                f.read(1, 5, 2_000);
            }
            assert_eq!(f.l1(inst).peek(5).map(|e| e.version), Some(2));
            for k in 1_000..1_200 {
                f.read(inst, k, 3_000);
            }
            assert!(f.l1(inst).peek(5).is_none(), "version 2 was evicted");
            assert_eq!(
                f.l1_put(inst, 5, 1, Some("5 v1".into()), 4_000),
                PutOutcome::RejectedOlder,
                "{policy:?}, instance {inst}"
            );
            assert_eq!(f.read(inst, 5, 5_000).version, 2);
        }
    }
}

/// Bug: a write first forgets the running fetch and then takes the lock of
/// the L1 to change it. In between, a new fetch can bring version 2, other
/// keys can evict it, and the old fetch can store version 1: no floor yet.
#[test]
fn regression_a_new_fetch_starts_before_the_floor_is_set() {
    // Instance 0 is the writer, instance 1 hears of the write.
    for inst in [0, 1] {
        let f: Fleet<String> = Fleet::new(FleetConfig::default(), |id| format!("{id} v1"));
        let (end_fetch, fetch_ends) = mpsc::channel::<()>();
        let f = &f;
        thread::scope(move |s| {
            s.spawn(move || {
                f.flights(inst).run(5, || {
                    let _ = fetch_ends.recv();
                    f.read((inst + 1) % 4, 5, 0)
                })
            });
            wait_until(|| f.flights(inst).in_flight() == 1);
            let l1 = f.l1(inst);
            let writer = s.spawn(move || f.write(0, 5, "5 v2".into(), 1_000));
            wait_until(|| f.db().version(5) == 2);
            // The write cannot reach this L1 now. As long as that is so, no
            // new fetch may start: the old one is still the shared one.
            for _ in 0..200 {
                assert_eq!(f.flights(inst).in_flight(), 1, "instance {inst}");
                thread::sleep(Duration::from_millis(1));
            }
            drop(l1);
            assert_eq!(writer.join().unwrap(), (2, 0));
            assert_eq!(f.flights(inst).in_flight(), 0, "forgotten");
            assert_eq!(f.l1(inst).floors(), 1);
            end_fetch.send(()).unwrap();
        });
    }
}

/// Bug: a full floor table is emptied, so right after a burst of writes
/// the newest write of all has no floor.
#[test]
fn regression_full_floor_table_forgets_the_newest_writes() {
    let mut c: NearCache<u32> = NearCache::new(L1Config {
        capacity: 100,
        ..L1Config::default()
    });
    for k in 0..101u64 {
        c.invalidate(k, 2, k);
    }
    assert_eq!(c.stats().floor_overflows, 1);
    for k in [60, 99, 100] {
        assert_eq!(
            c.put(k, 1, Some(1), 4, 200),
            PutOutcome::RejectedOlder,
            "key {k}"
        );
    }
}

/// Bug: the writer's own L1 is not updated (the bus skips the sender), so a
/// user who saves a profile and reloads sees the old one.
#[test]
fn regression_writer_reads_its_own_stale_l1() {
    let f: Fleet<String> = Fleet::new(FleetConfig::default(), |id| id.to_string());
    f.read(0, 3, 0);
    f.write(0, 3, "mine".into(), 1_000);
    assert_eq!(f.read(0, 3, 2_000).value.as_deref(), Some("mine"));
}

/// Bug: the W-TinyLFU sketch never halves its counters, so keys that were
/// hot an hour ago keep winning admission forever and new hot keys never
/// get in.
#[test]
fn regression_tinylfu_sketch_never_ages() {
    let mut s = FrequencySketch::new(100);
    for _ in 0..15 {
        s.increment(1);
    }
    assert_eq!(s.frequency(1), 15);
    for k in 1_000..2_000u64 {
        s.increment(k);
    }
    assert!(s.resets() >= 1);
    assert!(s.frequency(1) <= 8, "halved: {}", s.frequency(1));
    let mut frozen = FrequencySketch::new(100).without_aging();
    for _ in 0..15 {
        frozen.increment(1);
    }
    for k in 1_000..2_000u64 {
        frozen.increment(k);
    }
    assert_eq!(frozen.frequency(1), 15, "what goes wrong without aging");
}

/// Bug: replicas are the next `r` points on the ring, which can be two
/// virtual nodes of the same node: both copies die together.
#[test]
fn regression_ring_owners_repeat_a_node() {
    let ring = Ring::with_nodes(6, 128);
    for key in 0..20_000u64 {
        let o = ring.owners(key, 3);
        let distinct: BTreeSet<_> = o.iter().collect();
        assert_eq!(distinct.len(), 3, "key {key}: {o:?}");
    }
}

/// Bug: the endpoint label is the raw path, so random paths create a new
/// metric series each (memory and scrape size grow without bound).
#[test]
fn regression_unbounded_metric_labels_from_random_paths() {
    let svc = Arc::new(CacheService::new(default_fleet()));
    let h = svc.clone().handler();
    for i in 0..200 {
        let req = Request {
            method: "GET".into(),
            path: format!("/x{i}/y"),
            query: vec![],
            headers: vec![],
            body: vec![],
        };
        h(&req);
    }
    let text = svc.render_metrics();
    let series = text
        .lines()
        .filter(|l| l.starts_with("mlc_http_requests_total{"))
        .count();
    assert_eq!(series, 1, "{text}");
}

/// Bug: the invalidation floors (kept for keys not in L1) are never
/// dropped, so a stream of writes to keys an instance never reads grows
/// its memory without bound.
#[test]
fn regression_invalidation_floor_grows_without_bound() {
    let mut c: NearCache<u32> = NearCache::new(L1Config {
        capacity: 100,
        ..L1Config::default()
    });
    for k in 0..100_000u64 {
        c.invalidate(k, 2, k * 10);
    }
    assert!(c.floors() <= 100, "{}", c.floors());
}

/// Bug: the stack distance counts the distinct keys between two accesses
/// but forgets the key itself, so the curve says size N hits what really
/// needs N + 1 (and the sizing is one step too small).
#[test]
fn regression_stack_distance_off_by_one() {
    let sd = stack_distances(&[1, 2, 1]);
    assert_eq!(sd.hits(1), 0, "size 1 holds only key 2 when 1 comes back");
    assert_eq!(sd.hits(2), 1);
    let trace: Vec<u64> = (0..5_000u64).map(|i| (i * i + 7 * i) % 97).collect();
    let sd = stack_distances(&trace);
    for size in 1..=100 {
        assert_eq!(sd.hits(size), lru_hits(&trace, size), "size {size}");
    }
}

/// Bug: the client keeps sending requests to a dead L2 node after the
/// failure detector marked it down, so every read of its keys waits out a
/// timeout for the whole outage.
#[test]
fn regression_dead_l2_node_still_timed_out_after_detection() {
    let mut c = l2(L2Config::default());
    let key = 5;
    c.set(key, 1, Some(1), 4, 0);
    let primary = c.ring().owners(key, 2)[0];
    c.fail(primary, 1_000_000);
    let before = c.get(key, 1_100_000);
    assert_eq!(
        before.timeouts, 1,
        "before detection: one timeout, then the second copy"
    );
    assert_eq!(before.found.map(|(v, _)| v), Some(1));
    let after = c.get(key, 1_000_000 + c.config().detect_ms * 1_000);
    assert_eq!(after.timeouts, 0);
    assert_eq!(after.found.map(|(v, _)| v), Some(1));
}
