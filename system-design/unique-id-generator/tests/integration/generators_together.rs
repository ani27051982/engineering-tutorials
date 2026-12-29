//! The ID schemes used together, without HTTP.
//!
//! Author: Animesh Kumar Dubey

use idgen::clock::{Clock, FakeClock};
use idgen::rng::SplitMix64;
use idgen::snowflake::{decompose, Snowflake, TUTORIAL_EPOCH_MS};
use idgen::ticket::{SegmentAllocator, TicketPair};
use idgen::ulid::{MonotonicUlid, Ulid};
use idgen::uuid::{Uuid, UuidV7Generator};
use std::collections::HashSet;
use std::sync::Arc;

/// Every time-based scheme made on the same clock agrees on the time: the
/// Snowflake timestamp (plus its epoch), the UUID v7 prefix and the ULID
/// prefix all decode to the clock's millisecond.
#[test]
fn time_based_schemes_agree_on_the_timestamp() {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 123_456));
    let mut sf = Snowflake::new(clock.clone(), TUTORIAL_EPOCH_MS, 3, 9).unwrap();
    let mut v7 = UuidV7Generator::new(clock.clone(), Box::new(SplitMix64::new(1)));
    let mut ulid = MonotonicUlid::new(clock.clone(), Box::new(SplitMix64::new(2)));
    for _ in 0..5 {
        let now = clock.now_ms();
        let p = decompose(sf.next_id().unwrap());
        assert_eq!(p.timestamp_ms + TUTORIAL_EPOCH_MS, now);
        assert_eq!((p.datacenter, p.worker), (3, 9));
        assert_eq!(v7.next().timestamp_ms(), Some(now));
        assert_eq!(ulid.next().unwrap().timestamp_ms(), now);
        clock.advance(17);
    }
}

/// Text round trips: what the generators print, the parsers read back.
#[test]
fn generated_ids_parse_back_to_the_same_value() {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS));
    let mut rng = SplitMix64::new(99);
    let mut ulids = MonotonicUlid::new(clock.clone(), Box::new(SplitMix64::new(5)));
    for i in 0..200 {
        let v4 = Uuid::new_v4(&mut rng);
        assert_eq!(Uuid::parse(&v4.to_string()).unwrap(), v4);
        let v7 = Uuid::new_v7(clock.now_ms(), &mut rng);
        assert_eq!(Uuid::parse(&v7.to_string().to_uppercase()).unwrap(), v7);
        let u = ulids.next().unwrap();
        assert_eq!(Ulid::parse(&u.to_string()).unwrap(), u);
        assert_eq!(Ulid::parse(&u.to_string().to_lowercase()).unwrap(), u);
        if i % 3 == 0 {
            clock.advance(1);
        }
    }
}

/// Sorting the text of time-ordered IDs sorts them by time: true for UUID v7
/// across milliseconds and for ULID always (monotonic), never promised for
/// UUID v4.
#[test]
fn string_order_follows_time_for_v7_and_ulid() {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS));
    let mut v7 = UuidV7Generator::new(clock.clone(), Box::new(SplitMix64::new(3)));
    let mut ulid = MonotonicUlid::new(clock.clone(), Box::new(SplitMix64::new(4)));
    let (mut v7s, mut ulids) = (Vec::new(), Vec::new());
    for i in 0..300 {
        v7s.push(v7.next().to_string());
        ulids.push(ulid.next().unwrap().to_string());
        if i % 4 == 3 {
            clock.advance(1); // four IDs per millisecond
        }
    }
    // UUID v7: ordered across milliseconds (within one they are random).
    for w in v7s.chunks(4).collect::<Vec<_>>().windows(2) {
        assert!(w[0].iter().max() < w[1].iter().min());
    }
    // ULID: every one is greater than the one before.
    assert!(ulids.windows(2).all(|w| w[0] < w[1]));
}

/// 32 workers of one datacenter, all in the same millisecond, each making a
/// full 4,096 IDs: 131,072 IDs and not one duplicate, because the worker
/// bits differ even when time and sequence are the same.
#[test]
fn many_workers_in_one_millisecond_never_collide() {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 5));
    let mut seen = HashSet::new();
    for worker in 0..32 {
        // Each worker has its own clock so one worker's wait does not move
        // the others; they all read the same millisecond.
        let own = Arc::new(FakeClock::new(clock.now_ms()));
        let mut g = Snowflake::new(own, TUTORIAL_EPOCH_MS, 1, worker).unwrap();
        for _ in 0..4096 {
            assert!(seen.insert(g.next_id().unwrap()));
        }
    }
    assert_eq!(seen.len(), 32 * 4096);
}

/// A client that crashes loses its cached segment, and the next client to
/// use the same ticket databases never reissues it: gaps, never duplicates.
/// (The pair is moved from one allocator to the next, standing for "the same
/// two databases", which keep running. A restart of the ticket servers
/// themselves is tested in ticket.rs and in tests/cmd.)
#[test]
fn a_crashed_client_leaves_gaps_never_duplicates() {
    let mut a = SegmentAllocator::new(TicketPair::new(), 50, 10).unwrap();
    let issued_a: Vec<u64> = (0..120).map(|_| a.next_id().unwrap()).collect();
    a.restart(); // the crash: cached tickets are gone
    let mut b = SegmentAllocator::new(std::mem::take(a.source_mut()), 50, 10).unwrap();
    let issued_b: Vec<u64> = (0..120).map(|_| b.next_id().unwrap()).collect();
    let mut seen = HashSet::new();
    for id in issued_a.iter().chain(&issued_b) {
        assert!(seen.insert(*id), "ticket {id} issued twice");
    }
    // A crashed holding 30 tickets of the segment 101..=199 (odd) from
    // server A; nobody will ever issue them.
    let lost: Vec<u64> = (141..=199).step_by(2).collect();
    assert_eq!(lost.len(), 30);
    assert!(lost.iter().all(|t| !seen.contains(t)));
    // B's first tickets are below some of A's: IDs from different clients
    // interleave, which is why ticket IDs are only roughly ordered.
    assert!(issued_b.iter().min() < issued_a.iter().max());
}

/// The segment allocator rides out a short outage of both ticket servers:
/// callers see no error while buffered IDs last, and the allocator recovers
/// as soon as one server is back.
#[test]
fn segment_cache_hides_a_short_outage_of_both_servers() {
    let mut a = SegmentAllocator::new(TicketPair::new(), 100, 50).unwrap();
    assert_eq!(a.next_id().unwrap(), 1);
    assert_eq!(a.cached(), 99, "no prefetch while more than 50 are left");
    for _ in 0..49 {
        a.next_id().unwrap();
    }
    assert_eq!(
        a.cached(),
        50 + 100,
        "half used: the next segment was prefetched"
    );
    a.source_mut().set_up("A", false);
    a.source_mut().set_up("B", false);
    let mut served = 0;
    while a.next_id().is_ok() {
        served += 1;
    }
    assert_eq!(
        served, 150,
        "every cached ID is still served during the outage"
    );
    assert!(a.failed_fetches() > 0);
    a.source_mut().set_up("A", true);
    assert!(
        a.next_id().is_ok(),
        "recovers as soon as one server is back"
    );
}
