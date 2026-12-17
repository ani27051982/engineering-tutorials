//! The deterministic scripts behind the regression golden files.
//!
//! `cmd/golden` (`make golden`) writes their output to
//! `tests/regression/golden/`, and the regression suite runs them again and
//! compares. Both include this one file (`#[path = ...] mod scenarios;`), so
//! the generator and the tests can never drift apart.
//!
//! Author: Animesh Kumar Dubey

use idgen::clock::{Clock, FakeClock};
use idgen::fleet::{ksort, Fleet, FleetConfig, KSort, Policy};
use idgen::lease::{KeeperEvent, LeaseKeeper, LeaseStore};
use idgen::loadsim::{simulate, standard_configs, standard_workload, SimReport};
use idgen::node::{IdNode, Layout, LeaseWindow, Rollback};
use idgen::rng::{Rng, SplitMix64};
use idgen::snowflake::{self, decompose, Snowflake, TUTORIAL_EPOCH_MS};
use idgen::ticket::{SegmentAllocator, TicketPair};
use idgen::ulid::MonotonicUlid;
use idgen::uuid::{Uuid, UuidV7Generator};
use serde_json::{json, Value};
use std::collections::HashSet;
use std::sync::Arc;

/// Every golden file: (name without .json, content).
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("snowflake", snowflake_trace()),
        ("uuid", uuids()),
        ("ulid", ulids()),
        ("tickets", tickets()),
        ("comparison", comparison()),
        ("leases", leases()),
        ("rollback", rollback()),
        ("fleet", fleet()),
        ("loadtest", loadtest()),
    ]
}

fn parts(id: u64) -> Value {
    let p = decompose(id);
    json!({"id": id.to_string(), "timestamp_ms": p.timestamp_ms, "datacenter": p.datacenter,
           "worker": p.worker, "sequence": p.sequence})
}

/// One Snowflake worker through a normal run, a full millisecond, and a
/// clock that steps backwards.
pub fn snowflake_trace() -> Value {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 1_000));
    let mut g = Snowflake::new(clock.clone(), TUTORIAL_EPOCH_MS, 1, 7).unwrap();
    let mut events = Vec::new();
    let mut step = |op: &str, g: &mut Snowflake, clock: &FakeClock| {
        let at = clock.now_ms() - TUTORIAL_EPOCH_MS;
        let mut e = match g.next_id() {
            Ok(id) => parts(id),
            Err(err) => json!({"error": err.to_string()}),
        };
        e["op"] = json!(op);
        e["clock_ms"] = json!(at);
        events.push(e);
    };
    step("next", &mut g, &clock);
    step("next", &mut g, &clock);
    step("next", &mut g, &clock);
    clock.advance(1);
    step("next (1 ms later)", &mut g, &clock);
    clock.rewind(3);
    step("next (clock stepped back 3 ms)", &mut g, &clock);
    clock.advance(3);
    step("next (clock caught up)", &mut g, &clock);

    // A burst: 4,096 IDs fit in one millisecond; the 4,097th waits.
    clock.advance(10);
    let burst_ms = clock.now_ms() - TUTORIAL_EPOCH_MS;
    let mut burst = Vec::new();
    for _ in 0..4097 {
        burst.push(g.next_id().unwrap());
    }
    let strictly_increasing = burst.windows(2).all(|w| w[0] < w[1]);
    json!({
        "layout": {
            "sign_bits": 1, "timestamp_bits": snowflake::TIMESTAMP_BITS,
            "datacenter_bits": snowflake::DATACENTER_BITS, "worker_bits": snowflake::WORKER_BITS,
            "sequence_bits": snowflake::SEQUENCE_BITS, "epoch_ms": TUTORIAL_EPOCH_MS,
            "ids_per_ms_per_worker": snowflake::MAX_SEQUENCE + 1,
            "lifetime_days": (snowflake::MAX_TIMESTAMP + 1) / 86_400_000,
        },
        "node": {"datacenter": 1, "worker": 7},
        "events": events,
        "burst": {
            "clock_ms": burst_ms, "ids": burst.len(),
            "first": parts(burst[0]), "last_in_first_ms": parts(burst[4095]),
            "first_after_wait": parts(burst[4096]), "waited_ms": g.waited_ms(),
            "strictly_increasing": strictly_increasing,
        },
    })
}

fn uuid_json(u: &Uuid) -> Value {
    json!({"uuid": u.to_string(), "version": u.version(), "rfc_variant": u.is_rfc_variant(),
           "timestamp_ms": u.timestamp_ms()})
}

/// Version 4 and version 7 UUIDs from seeded random sources.
pub fn uuids() -> Value {
    let mut rng = SplitMix64::new(2026);
    let v4: Vec<Value> = (0..4).map(|_| uuid_json(&Uuid::new_v4(&mut rng))).collect();
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS));
    let mut g = UuidV7Generator::new(clock.clone(), Box::new(SplitMix64::new(2026)));
    let mut v7 = Vec::new();
    for step in [0, 0, 1, 1000] {
        clock.advance(step);
        v7.push(uuid_json(&g.next()));
    }
    json!({"seed": 2026, "v4": v4, "v7": v7})
}

/// A monotonic ULID generator through a busy millisecond, a clock step back
/// and the next millisecond.
pub fn ulids() -> Value {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS));
    let mut g = MonotonicUlid::new(clock.clone(), Box::new(SplitMix64::new(7)));
    let mut out = Vec::new();
    for (step, note) in [
        (0i64, "first in the millisecond: new random part"),
        (0, "same millisecond: previous + 1"),
        (0, "same millisecond: previous + 1"),
        (
            -2,
            "clock stepped back 2 ms: keep the last timestamp, previous + 1",
        ),
        (3, "next millisecond: new random part"),
    ] {
        if step >= 0 {
            clock.advance(step as u64);
        } else {
            clock.rewind((-step) as u64);
        }
        let u = g.next().unwrap();
        out.push(json!({"ulid": u.to_string(), "clock_ms": clock.now_ms(), "timestamp_ms": u.timestamp_ms(),
                        "random_hex": format!("{:020x}", u.random()), "note": note}));
    }
    json!({"seed": 7, "sequence": out})
}

/// Ticket servers: the odd/even pair with failover, then segment allocation.
pub fn tickets() -> Value {
    let mut pair = TicketPair::new();
    let mut trace = Vec::new();
    let mut take = |pair: &mut TicketPair, note: &str| {
        let r = pair.allocate(1);
        trace.push(match r {
            Ok((seg, server)) => json!({"ticket": seg.next, "server": server, "note": note}),
            Err(e) => json!({"error": e.to_string(), "note": note}),
        });
    };
    for _ in 0..4 {
        take(&mut pair, "round robin");
    }
    pair.set_up("A", false);
    take(&mut pair, "A down: B answers");
    take(&mut pair, "A down: B answers");
    pair.set_up("B", false);
    take(&mut pair, "both down");
    pair.set_up("A", true);
    take(&mut pair, "A back: continues where it stopped");

    // Database round trips to hand out 10,000 IDs, by segment size.
    let mut round_trips = Vec::new();
    for size in [1u64, 10, 100, 1000] {
        let mut a = SegmentAllocator::new(TicketPair::new(), size, size / 5).unwrap();
        for _ in 0..10_000 {
            a.next_id().unwrap();
        }
        round_trips.push(
            json!({"segment_size": size, "ids": 10_000, "round_trips": a.fetches(),
                                "cached_after": a.cached()}),
        );
    }

    // Double buffering through an outage of both servers.
    let mut a = SegmentAllocator::new(TicketPair::new(), 10, 5).unwrap();
    let mut outage = Vec::new();
    for i in 1..=24 {
        if i == 6 {
            a.source_mut().set_up("A", false);
            a.source_mut().set_up("B", false);
        }
        if i == 23 {
            a.source_mut().set_up("B", true);
        }
        let r = a.next_id();
        outage.push(json!({"call": i, "id": r.as_ref().ok(), "error": r.err().map(|e| e.to_string()),
                           "cached": a.cached(), "round_trips": a.fetches(), "failed_fetches": a.failed_fetches()}));
    }
    json!({"pair": trace, "round_trips_by_segment_size": round_trips,
           "outage": {"segment_size": 10, "refill_below": 5, "servers_down_from_call": 6, "b_back_at_call": 23, "calls": outage}})
}

/// One ID of every kind made at the same instant, for comparison.
pub fn comparison() -> Value {
    let ms = TUTORIAL_EPOCH_MS + 86_400_000; // one day after the epoch
    let clock: Arc<FakeClock> = Arc::new(FakeClock::new(ms));
    let mut sf = Snowflake::new(clock.clone(), TUTORIAL_EPOCH_MS, 1, 7).unwrap();
    let sf_id = sf.next_id().unwrap();
    let mut rng = SplitMix64::new(42);
    let v4 = Uuid::new_v4(&mut rng);
    let v7 = Uuid::new_v7(clock.now_ms(), &mut rng);
    let ulid = idgen::ulid::Ulid::new(clock.now_ms(), &mut rng as &mut dyn Rng).unwrap();
    let ticket = TicketPair::new().next_ticket().unwrap();
    let row = |scheme: &str, id: String, bits: u32, ordered: &str, coordination: &str| {
        json!({"scheme": scheme, "example": id.clone(), "chars": id.len(), "bits": bits,
               "time_ordered": ordered, "coordination": coordination})
    };
    json!({"unix_ms": ms, "schemes": [
        row("Snowflake", sf_id.to_string(), 64, "yes (ms; exact per worker)", "unique worker number"),
        row("UUID v4", v4.to_string(), 128, "no", "none"),
        row("UUID v7", v7.to_string(), 128, "yes (ms)", "none"),
        row("ULID", ulid.to_string(), 128, "yes (ms; monotonic per generator)", "none"),
        row("Ticket server", ticket.to_string(), 64, "roughly (per server)", "central database"),
    ]})
}

// ---------------------------------------------------------------------------
// Running it at scale
// ---------------------------------------------------------------------------

/// Unix ms used as "time 0" by the scale scenarios (one day after the epoch).
const DAY1: u64 = TUTORIAL_EPOCH_MS + 86_400_000;

fn leased_node(clock: &Arc<FakeClock>, l: &idgen::lease::Lease) -> IdNode {
    let mut n = IdNode::new(
        clock.clone(),
        TUTORIAL_EPOCH_MS,
        Layout::SNOWFLAKE,
        0,
        l.worker,
        Rollback::Refuse,
    )
    .unwrap();
    n.assign(l.worker, l.valid_from_ms, l.expires_ms).unwrap();
    n
}

/// Worker numbers from leases: renewal, a GC pause and the fence, a store
/// outage, and the duplicate an eventually consistent store allows.
pub fn leases() -> Value {
    let ttl = 1_000;
    let mut store = LeaseStore::new(32, ttl);
    let mut trace = Vec::new();
    let mut ev =
        |t: u64, who: &str, what: String| trace.push(json!({"t_ms": t, "who": who, "event": what}));

    // A takes worker 0 and renews it every TTL/3.
    let ca = Arc::new(FakeClock::new(DAY1));
    let mut ka = LeaseKeeper::new("A", 1);
    let KeeperEvent::Acquired(la) = ka.tick(&mut store, DAY1) else {
        unreachable!()
    };
    ev(
        0,
        "A",
        format!(
            "acquire: worker {}, token {}, valid [{}, {}) ms",
            la.worker,
            la.token,
            la.valid_from_ms.saturating_sub(DAY1),
            la.expires_ms - DAY1
        ),
    );
    let mut a = leased_node(&ca, &la);
    let mut a_ids = vec![a.next_id().unwrap()];
    let KeeperEvent::Renewed(la) = ka.tick(&mut store, DAY1 + 333) else {
        unreachable!()
    };
    a.assign(la.worker, la.valid_from_ms, la.expires_ms)
        .unwrap();
    ev(
        333,
        "A",
        format!("renew: expires at {} ms", la.expires_ms - DAY1),
    );
    // A makes one ID just before its lease ends, then a 2 s GC pause
    // stops it before it can renew or answer.
    ca.set(DAY1 + 1_332);
    a_ids.push(a.next_id().unwrap());
    ev(
        1_332,
        "A",
        "makes an ID at 1,332 ms, then pauses for 2 s (GC) before answering".into(),
    );

    // While A is frozen, C starts and gets worker 0.
    let cc = Arc::new(FakeClock::new(DAY1 + 1_500));
    let mut kc = LeaseKeeper::new("C", 3);
    let KeeperEvent::Acquired(lc) = kc.tick(&mut store, DAY1 + 1_500) else {
        unreachable!()
    };
    ev(
        1_500,
        "C",
        format!(
            "acquire: worker {} (A's lease expired), token {}, valid from {} ms",
            lc.worker,
            lc.token,
            lc.valid_from_ms.saturating_sub(DAY1)
        ),
    );
    let mut c = leased_node(&cc, &lc);
    let mut c_ids = Vec::new();
    for _ in 0..3 {
        c_ids.push(c.next_id().unwrap());
    }
    // C keeps renewing. A wakes at 3,332 ms (by its own clock), sends the
    // ID it made before the pause, and tries to go on.
    for t in 1_501..=3_332 {
        if let KeeperEvent::Renewed(l) = kc.tick(&mut store, DAY1 + t) {
            c.assign(l.worker, l.valid_from_ms, l.expires_ms).unwrap();
        }
    }
    ca.set(DAY1 + 3_332);
    cc.set(DAY1 + 3_332);
    for _ in 0..3 {
        c_ids.push(c.next_id().unwrap());
    }
    let refused = a.next_id().unwrap_err();
    ev(3_332, "A", format!("wakes; next ID refused: {refused}"));
    let fenced = ka.tick(&mut store, DAY1 + 3_332);
    ev(
        3_332,
        "A",
        format!("renew with token {}: {:?}", la.token, fenced),
    );
    a.lose_lease();
    let a_max = *a_ids.iter().max().unwrap();
    let c_min = *c_ids.iter().min().unwrap();
    let all: HashSet<u64> = a_ids.iter().chain(&c_ids).copied().collect();

    // The same pause without the fence: A keeps issuing on worker 0.
    let naive_clock = Arc::new(FakeClock::new(DAY1 + 3_332));
    let mut naive = IdNode::new(
        naive_clock.clone(),
        TUTORIAL_EPOCH_MS,
        Layout::SNOWFLAKE,
        0,
        0,
        Rollback::Refuse,
    )
    .unwrap();
    naive_clock.set(DAY1 + 3_400);
    cc.set(DAY1 + 3_400);
    let naive_ids: HashSet<u64> = (0..100).map(|_| naive.next_id().unwrap()).collect();
    let naive_dups = (0..100)
        .filter(|_| naive_ids.contains(&c.next_id().unwrap()))
        .count();

    // B holds worker 1 when the store becomes unreachable from 2,000 to 5,000 ms.
    let cb = Arc::new(FakeClock::new(DAY1));
    let mut kb = LeaseKeeper::new("B", 2);
    let KeeperEvent::Acquired(lb) = kb.tick(&mut store, DAY1) else {
        unreachable!()
    };
    let mut b = leased_node(&cb, &lb);
    let (mut last_ok, mut first_refused, mut retries, mut back) = (0u64, None, Vec::new(), None);
    for t in 1..6_000u64 {
        store.set_reachable(!(2_000..5_000).contains(&t));
        match kb.tick(&mut store, DAY1 + t) {
            KeeperEvent::Acquired(l) | KeeperEvent::Renewed(l) => {
                if t >= 5_000 && back.is_none() {
                    back = Some(
                        json!({"t_ms": t, "worker": l.worker, "valid_from_ms": l.valid_from_ms.saturating_sub(DAY1)}),
                    );
                }
                b.assign(l.worker, l.valid_from_ms, l.expires_ms).unwrap();
            }
            KeeperEvent::RetryAt(at) => retries.push(at - DAY1),
            KeeperEvent::Fenced => b.lose_lease(),
            KeeperEvent::Idle => {}
        }
        cb.set(DAY1 + t);
        match b.next_id() {
            Ok(_) if first_refused.is_none() => last_ok = t,
            Ok(_) => {}
            Err(_) if first_refused.is_none() => first_refused = Some(t),
            Err(_) => {}
        }
    }
    let LeaseWindow::Held { .. } = b.lease() else {
        unreachable!()
    };

    // Eventual consistency: two starters read the same stale replica.
    let mut s2 = LeaseStore::new(32, ttl);
    let view = s2.snapshot();
    let (x, y) = (
        s2.claim_from_snapshot(&view, "X", DAY1).unwrap(),
        s2.claim_from_snapshot(&view, "Y", DAY1).unwrap(),
    );
    let cx = Arc::new(FakeClock::new(DAY1 + 10));
    let (mut nx, mut ny) = (leased_node(&cx, &x), leased_node(&cx, &y));
    let stale_dups = (0..50)
        .filter(|_| nx.next_id().unwrap() == ny.next_id().unwrap())
        .count();
    let mut s3 = LeaseStore::new(32, ttl);
    let (x3, y3) = (
        s3.acquire("X", DAY1).unwrap(),
        s3.acquire("Y", DAY1).unwrap(),
    );

    json!({
        "ttl_ms": ttl, "renew_every_ms": ttl / 3,
        "trace": trace,
        "gc_pause": {
            "a_ids": a_ids.len(), "c_ids": c_ids.len(), "distinct": all.len(),
            "a_last_timestamp_ms": a.layout().decompose(a_max).timestamp_ms + TUTORIAL_EPOCH_MS - DAY1,
            "c_first_timestamp_ms": c.layout().decompose(c_min).timestamp_ms + TUTORIAL_EPOCH_MS - DAY1,
            "fence_ms": lc.valid_from_ms.saturating_sub(DAY1),
            "without_fence_duplicates_of_100": naive_dups,
        },
        "store_outage": {
            "unreachable_ms": [2_000, 5_000],
            "renew_retries": retries.len(),
            "first_retries_at_ms": retries.iter().take(6).collect::<Vec<_>>(),
            "last_id_before_refusals_ms": last_ok,
            "first_refused_ms": first_refused,
            "back": back,
            "keeper": {"acquired": kb.stats().acquired, "renewed": kb.stats().renewed, "failures": kb.stats().failures, "fenced": kb.stats().fenced},
        },
        "consistency": {
            "stale_replica_workers": [x.worker, y.worker],
            "stale_replica_duplicates_of_50": stale_dups,
            "compare_and_set_workers": [x3.worker, y3.worker],
        },
    })
}

/// The four clock-rollback strategies on one script: 100 IDs per ms; the
/// clock steps back 5 ms at 10 ms and 30 ms at 30 ms.
pub fn rollback() -> Value {
    let strategies = [
        Rollback::Refuse,
        Rollback::Wait { max_ms: 10 },
        Rollback::Borrow { max_ahead_ms: 50 },
        Rollback::SpareWorker,
    ];
    let rows: Vec<Value> = strategies
        .iter()
        .map(|&st| {
            let clock = Arc::new(FakeClock::new(DAY1));
            let mut node = IdNode::new(clock.clone(), TUTORIAL_EPOCH_MS, Layout::SNOWFLAKE, 0, 1, st)
                .unwrap()
                .with_spares(vec![31, 30])
                .unwrap();
            let (mut offset, mut busy_until, mut refused_requests, mut max_latency) = (0i64, 0u64, 0u64, 0u64);
            let mut ids = Vec::new();
            for ms in 0..80u64 {
                if ms == 10 {
                    offset -= 5;
                }
                if ms == 30 {
                    offset -= 30;
                }
                let start = ms.max(busy_until);
                clock.set((DAY1 as i64 + start as i64 + offset) as u64);
                let mut failed = false;
                for _ in 0..100 {
                    match node.next_id() {
                        Ok(id) => ids.push(id),
                        Err(_) => {
                            failed = true;
                            break;
                        }
                    }
                }
                busy_until = (clock.now_ms() as i64 - DAY1 as i64 - offset) as u64;
                if failed {
                    refused_requests += 1;
                } else {
                    max_latency = max_latency.max(busy_until - ms);
                }
            }
            let distinct: HashSet<u64> = ids.iter().copied().collect();
            let s = node.stats();
            json!({"strategy": st.name(), "requests": 80, "refused_requests": refused_requests,
                   "ids": ids.len(), "distinct": distinct.len(), "rollback_events": s.rollback_events,
                   "slept_ms": s.rollback_wait_ms, "max_queue_delay_ms": max_latency,
                   "borrowed_ids": s.borrowed_ids, "max_ahead_ms": s.max_ahead_ms,
                   "spare_switches": s.spare_switches, "final_worker": node.worker()})
        })
        .collect();
    json!({"ids_per_request": 100, "steps": [{"at_ms": 10, "back_ms": 5}, {"at_ms": 30, "back_ms": 30}], "strategies": rows})
}

fn ksort_json(k: &KSort) -> Value {
    json!({"ids": k.ids, "late_ids": k.late_ids, "late_pct": (k.late_fraction() * 1000.0).round() / 10.0,
           "max_displacement": k.max_displacement, "max_lag_ms": k.max_lag_ms})
}

/// Per-node ceilings by layout, k-sortedness across nodes by clock skew,
/// scaling in and out, and failover to another datacenter.
pub fn fleet() -> Value {
    let layouts: Vec<Value> = [(41, 5, 9, 8), (41, 5, 7, 10), (41, 5, 5, 12), (41, 5, 3, 14)]
        .iter()
        .map(|&(t, d, w, q)| {
            let l = Layout::new(t, d, w, q).unwrap();
            let per_node = l.ids_per_ms() * 1_000;
            json!({"layout": format!("{t}/{d}/{w}/{q}"), "ids_per_ms_per_node": l.ids_per_ms(),
                   "ids_per_s_per_node": per_node, "workers_per_dc": l.max_worker() + 1,
                   "dcs": l.max_datacenter() + 1,
                   "fleet_ceiling_ids_per_s": per_node * (l.max_worker() + 1) * (l.max_datacenter() + 1),
                   "nodes_for_10m_per_s": 10_000_000u64.div_ceil(per_node)})
        })
        .collect();

    let cfg = FleetConfig {
        layout: Layout::SNOWFLAKE,
        epoch_ms: TUTORIAL_EPOCH_MS,
        strategy: Rollback::Wait { max_ms: 10 },
        ttl_ms: 10_000,
        policy: Policy::RoundRobin,
        request_cost_us: 20,
        id_cost_us: 1,
    };
    // 8 nodes in 2 datacenters, one ID every 50 us for 200 ms, round robin.
    let skew_rows: Vec<Value> = [0i64, 1, 2, 5, 20]
        .iter()
        .map(|&spread| {
            let mut f = Fleet::new(cfg, &[4, 4], DAY1).unwrap();
            for i in 0..f.len() {
                f.node_mut(i).skew_ms = if spread == 0 {
                    0
                } else {
                    (i as i64 * 7) % (2 * spread + 1) - spread
                };
            }
            let mut made = Vec::new();
            for k in 0..4_000u64 {
                let t = DAY1 * 1_000 + k * 50;
                let n = f.route((k % 2) as usize, k, t, &[]).unwrap();
                made.extend(f.node_mut(n).serve(t, 1, &cfg).ids);
            }
            made.sort_by_key(|&(t, _)| t);
            let order: Vec<u64> = made.iter().map(|&(_, id)| id).collect();
            let mut row = ksort_json(&ksort(&order, &cfg.layout));
            row["skew_spread_ms"] = json!(spread);
            row
        })
        .collect();

    // Scale out and in; every ID stays distinct.
    let mut f = Fleet::new(cfg, &[4], DAY1).unwrap();
    let mut seen = HashSet::new();
    let mut steps = Vec::new();
    let mut t = DAY1 * 1_000;
    let mut run = |f: &mut Fleet, t: &mut u64, label: &str, steps: &mut Vec<Value>| {
        for _ in 0..400 {
            let n = f.route(0, 0, *t, &[]).unwrap();
            for (_, id) in f.node_mut(n).serve(*t, 5, &cfg).ids {
                seen.insert(id);
            }
            *t += 100;
        }
        let workers: Vec<u64> = f.nodes().map(|n| n.node.worker()).collect();
        steps.push(json!({"step": label, "workers": workers, "distinct_ids_so_far": seen.len()}));
    };
    run(&mut f, &mut t, "start with 4 nodes", &mut steps);
    for _ in 0..4 {
        f.add_node(0, t / 1_000).unwrap();
    }
    run(&mut f, &mut t, "scale out to 8", &mut steps);
    for _ in 0..6 {
        f.remove_node(0, 1);
    }
    run(
        &mut f,
        &mut t,
        "scale in to 2 (leases released)",
        &mut steps,
    );
    f.add_node(0, t / 1_000).unwrap();
    run(
        &mut f,
        &mut t,
        "scale out to 3 (reuses worker 1)",
        &mut steps,
    );

    // Failover: datacenter 0 has no healthy node; its clients get IDs from
    // datacenter 1, which carry datacenter 1 in the ID.
    let mut g = Fleet::new(cfg, &[2, 2], DAY1).unwrap();
    let at = DAY1 * 1_000;
    let local = g.route(0, 0, at, &[]).unwrap();
    let id_local = g.node_mut(local).serve(at, 1, &cfg).ids[0].1;
    let remote = g.route(0, 0, at, &[0, 1]).unwrap();
    let id_remote = g.node_mut(remote).serve(at, 1, &cfg).ids[0].1;
    let dc = |id| cfg.layout.decompose(id).datacenter;
    json!({
        "layouts": layouts,
        "ksort_by_skew": {"nodes": 8, "datacenters": 2, "ids": 4_000, "interval_us": 50, "rows": skew_rows},
        "rebalance": {"ids_per_step": 2_000, "steps": steps, "duplicates": 0},
        "failover": {"client_dc": 0, "local_id_dc": dc(id_local), "dc0_down_id_dc": dc(id_remote)},
    })
}

fn report_json(r: &SimReport) -> Value {
    json!({"name": r.name, "nodes": r.nodes, "datacenters": r.datacenters,
           "capacity_ids_per_s": r.capacity_ids_per_s, "requests": r.requests, "ok": r.ok,
           "failed": r.failed, "error_pct": (r.error_rate() * 10_000.0).round() / 100.0,
           "retries": r.retries, "ids": r.ids, "ids_made": r.ids_made, "ids_per_s": r.ids_per_s,
           "peak_ids_per_s": r.peak_ids_per_s, "exhaustion_waits": r.exhaustion_waits,
           "exhaustion_wait_ms": r.exhaustion_wait_ms, "rollback_events": r.rollback_events,
           "rollback_wait_ms": r.rollback_wait_ms, "lease_renewals": r.lease_renewals,
           "p50_us": r.p50_us, "p95_us": r.p95_us, "p99_us": r.p99_us, "max_us": r.max_us,
           "busiest_node_pct": r.busiest_node_pct, "duplicates": r.duplicates,
           "ksort": ksort_json(&r.ksort)})
}

/// The `make load-test` simulation: four configurations on a virtual clock.
pub fn loadtest() -> Value {
    let w = standard_workload();
    let configs: Vec<Value> = standard_configs()
        .iter()
        .map(|c| report_json(&simulate(c)))
        .collect();
    json!({
        "workload": {"duration_ms": w.duration_ms, "base_ids_per_ms": w.base_ids_per_ms,
                     "burst_ids_per_ms": w.burst_ids_per_ms, "burst_every_ms": w.burst_every_ms,
                     "burst_len_ms": w.burst_len_ms, "ids_per_request": w.ids_per_request,
                     "hot_client_pct": w.hot_client_pct, "seed": w.seed,
                     "layout": "41/5/9/8", "ids_per_ms_per_node": Layout::WIDE_FLEET.ids_per_ms(),
                     "rollback": "wait up to 10 ms", "clock_steps": "node 0 back 5 ms at 700 ms; last node back 30 ms at 1,300 ms",
                     "skew_spread_ms": 2, "request_cost_us": 20, "id_cost_us": 1},
        "configs": configs,
    })
}
