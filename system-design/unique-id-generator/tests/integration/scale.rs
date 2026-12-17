//! Running it at scale: leases, a GC pause, a store outage, a retry storm,
//! a multi-datacenter fleet with failover, scaling in and out.
//!
//! Author: Animesh Kumar Dubey

use idgen::clock::FakeClock;
use idgen::fleet::{Fleet, FleetConfig, Policy};
use idgen::lease::{KeeperEvent, Lease, LeaseKeeper, LeaseStore};
use idgen::node::{IdNode, Layout, NodeError, Rollback};
use idgen::rng::{Rng, SplitMix64};
use idgen::snowflake::TUTORIAL_EPOCH_MS;
use std::collections::HashSet;
use std::sync::Arc;

const T0: u64 = TUTORIAL_EPOCH_MS + 86_400_000;

fn node_for(clock: &Arc<FakeClock>, lease: &Lease) -> IdNode {
    let mut n = IdNode::new(
        clock.clone(),
        TUTORIAL_EPOCH_MS,
        Layout::SNOWFLAKE,
        0,
        lease.worker,
        Rollback::Refuse,
    )
    .unwrap();
    n.assign(lease.worker, lease.valid_from_ms, lease.expires_ms)
        .unwrap();
    n
}

fn cfg(policy: Policy) -> FleetConfig {
    FleetConfig {
        layout: Layout::SNOWFLAKE,
        epoch_ms: TUTORIAL_EPOCH_MS,
        strategy: Rollback::Wait { max_ms: 10 },
        ttl_ms: 1_000,
        policy,
        request_cost_us: 20,
        id_cost_us: 1,
    }
}

/// A holder freezes (GC) past its lease, another process gets the same
/// worker number, the first wakes up and carries on: the timestamp fence
/// refuses it, and the ID it made just before the pause is still unique.
#[test]
fn a_gc_pause_never_lets_two_processes_share_a_worker() {
    let mut store = LeaseStore::new(32, 1_000);
    let (ca, cb) = (Arc::new(FakeClock::new(T0)), Arc::new(FakeClock::new(T0)));
    let la = store.acquire("a", T0).unwrap();
    let mut a = node_for(&ca, &la);
    let mut ids = HashSet::new();
    for ms in [0, 500, 999] {
        ca.set(T0 + ms);
        assert!(ids.insert(a.next_id().unwrap()));
    }
    // Paused from 999 to 5,000 ms. b takes worker 0 at 2,000 ms.
    let lb = store.acquire("b", T0 + 2_000).unwrap();
    assert_eq!((lb.worker, lb.valid_from_ms), (la.worker, la.expires_ms));
    let mut b = node_for(&cb, &lb);
    for ms in 2_000..2_100 {
        cb.set(T0 + ms);
        assert!(ids.insert(b.next_id().unwrap()));
    }
    ca.set(T0 + 5_000);
    assert!(matches!(a.next_id(), Err(NodeError::LeaseExpired { .. })));
    assert!(store.renew(&la, T0 + 5_000).is_err(), "fenced by token");
    assert_eq!(ids.len(), 103);
}

/// While the store is unreachable a node serves until its lease runs out,
/// then the router has nowhere to send work; when the store is back the
/// node gets a lease again and no ID repeats.
#[test]
fn store_outage_degrades_to_refusals_and_recovers_without_duplicates() {
    let c = cfg(Policy::LeastLoaded);
    let mut f = Fleet::new(c, &[2], T0).unwrap();
    let mut seen = HashSet::new();
    let (mut served_during_outage, mut refused) = (0, 0);
    for ms in 0..6_000u64 {
        f.dcs[0].store.set_reachable(!(1_000..4_000).contains(&ms));
        f.tick_leases(T0 + ms);
        let at = (T0 + ms) * 1_000;
        match f.route(0, ms, at, &[]) {
            Some(k) => {
                let s = f.node_mut(k).serve(at, 3, &c);
                for (_, id) in s.ids {
                    assert!(seen.insert(id), "duplicate at {ms} ms");
                }
                if (1_000..4_000).contains(&ms) && s.error.is_none() {
                    served_during_outage += 1;
                }
            }
            None => refused += 1,
        }
    }
    // Leases were renewed up to ~1,000 ms, so they last to ~2,000 ms.
    assert!(
        (600..=1_000).contains(&served_during_outage),
        "{served_during_outage}"
    );
    assert!(refused > 1_500, "{refused}");
    let back = f
        .nodes()
        .filter(|n| n.healthy((T0 + 5_999) * 1_000))
        .count();
    assert_eq!(back, 2, "both nodes hold a lease again");
}

/// Sixteen keepers lose the store at the same moment. Jittered backoff
/// spreads their retries out instead of sending them as one wave.
#[test]
fn jittered_backoff_prevents_a_retry_storm() {
    let mut store = LeaseStore::new(32, 900);
    let mut keepers: Vec<LeaseKeeper> = (0..16)
        .map(|i| LeaseKeeper::new(&format!("k{i}"), i))
        .collect();
    for k in &mut keepers {
        assert!(matches!(k.tick(&mut store, 0), KeeperEvent::Acquired(_)));
    }
    store.set_reachable(false);
    let mut per_ms = std::collections::HashMap::new();
    for t in 300..3_000 {
        for k in &mut keepers {
            if !matches!(k.tick(&mut store, t), KeeperEvent::Idle) {
                *per_ms.entry(t).or_insert(0) += 1;
            }
        }
    }
    let first_wave = per_ms[&300];
    assert_eq!(first_wave, 16, "everyone's first renewal is due at once");
    let worst_after = per_ms
        .iter()
        .filter(|(&t, _)| t > 300)
        .map(|(_, &n)| n)
        .max()
        .unwrap();
    assert!(
        worst_after <= 3,
        "retries are spread out: {worst_after} in one ms"
    );
    assert!(per_ms.len() > 50, "{} distinct retry times", per_ms.len());
}

/// Two datacenters, the same worker numbers in both, random clients: every
/// ID is distinct, and with datacenter 0 down its clients are served by
/// datacenter 1.
#[test]
fn two_datacenters_never_collide_and_fail_over() {
    let c = cfg(Policy::LeastLoaded);
    let mut f = Fleet::new(c, &[3, 3], T0).unwrap();
    let mut rng = SplitMix64::new(9);
    let mut seen = HashSet::new();
    let mut dcs = [0u64; 2];
    for i in 0..10_000u64 {
        let at = T0 * 1_000 + i * 7;
        let client_dc = (rng.next_u64() % 2) as usize;
        let down: &[usize] = if i >= 5_000 { &[0, 1, 2] } else { &[] };
        let k = f.route(client_dc, rng.next_u64(), at, down).unwrap();
        for (_, id) in f.node_mut(k).serve(at, 2, &c).ids {
            assert!(seen.insert(id));
            dcs[c.layout.decompose(id).datacenter as usize] += 1;
        }
    }
    assert_eq!(seen.len(), 20_000);
    assert!(dcs[0] > 4_000 && dcs[1] > 14_000, "{dcs:?}");
}

/// Scale out, in, out again under load: released worker numbers come back
/// with a fence at the last timestamp their old holder used.
#[test]
fn scaling_under_load_keeps_ids_unique() {
    let c = cfg(Policy::RoundRobin);
    let mut f = Fleet::new(c, &[2], T0).unwrap();
    let mut seen = HashSet::new();
    let mut t = T0 * 1_000;
    for round in 0..12 {
        match round % 3 {
            0 => {
                f.add_node(0, t / 1_000).unwrap();
            }
            1 if f.dcs[0].nodes.len() > 1 => {
                f.remove_node(0, 0);
            }
            _ => {}
        }
        for _ in 0..500 {
            let k = f.route(0, 0, t, &[]).unwrap();
            for (_, id) in f.node_mut(k).serve(t, 4, &c).ids {
                assert!(seen.insert(id), "round {round}");
            }
            t += 30;
        }
        f.tick_leases(t / 1_000);
    }
    assert_eq!(seen.len(), 12 * 500 * 4);
}
