//! The deterministic scripts behind the regression golden files.
//!
//! `cmd/golden` (`make golden`) writes their output to
//! `tests/regression/golden/`, and the regression suite runs them again and
//! compares. Both include this one file (`#[path = ...] mod scenarios;`), so
//! the generator and the tests can never drift apart.
//!
//! Author: Animesh Kumar Dubey

use idgen::clock::{Clock, FakeClock};
use idgen::rng::{Rng, SplitMix64};
use idgen::snowflake::{self, decompose, Snowflake, TUTORIAL_EPOCH_MS};
use idgen::ticket::{SegmentAllocator, TicketPair};
use idgen::ulid::MonotonicUlid;
use idgen::uuid::{Uuid, UuidV7Generator};
use serde_json::{json, Value};
use std::sync::Arc;

/// Every golden file: (name without .json, content).
pub fn all() -> Vec<(&'static str, Value)> {
    vec![
        ("snowflake", snowflake_trace()),
        ("uuid", uuids()),
        ("ulid", ulids()),
        ("tickets", tickets()),
        ("comparison", comparison()),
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
