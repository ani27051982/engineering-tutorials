//! One test per bug that is easy to reintroduce. Each name says the bug.
//!
//! Author: Animesh Kumar Dubey

use idgen::clock::{Clock, FakeClock};
use idgen::http::json_string;
use idgen::rng::{Rng, SplitMix64};
use idgen::snowflake::{decompose, Snowflake, SnowflakeError, MAX_SEQUENCE, TUTORIAL_EPOCH_MS};
use idgen::ticket::{SegmentAllocator, TicketError, TicketPair};
use idgen::ulid::{MonotonicUlid, Ulid, UlidError};
use idgen::uuid::Uuid;
use std::collections::HashSet;
use std::sync::Arc;

fn snowflake(clock: &Arc<FakeClock>) -> Snowflake {
    Snowflake::new(clock.clone(), TUTORIAL_EPOCH_MS, 1, 7).unwrap()
}

/// Bug: the sequence wraps from 4,095 to 0 *in the same millisecond*, so
/// ID number 4,097 equals ID number 1.
#[test]
fn regression_sequence_overflow_wraps_into_a_duplicate() {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 50));
    let mut g = snowflake(&clock);
    let ids: Vec<u64> = (0..=MAX_SEQUENCE + 1)
        .map(|_| g.next_id().unwrap())
        .collect();
    assert_eq!(ids.iter().collect::<HashSet<_>>().len(), ids.len());
    let last = decompose(*ids.last().unwrap());
    assert_eq!(
        (last.timestamp_ms, last.sequence),
        (51, 0),
        "waited for the next ms"
    );
    assert_eq!(clock.slept_ms(), 1);
}

/// Bug: a clock that steps backwards is ignored (or "fixed" by using the
/// earlier time), which reissues IDs from those milliseconds.
#[test]
fn regression_clock_step_back_reissues_old_ids() {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 1_000));
    let mut g = snowflake(&clock);
    let mut seen: HashSet<u64> = (0..3).map(|_| g.next_id().unwrap()).collect();
    clock.rewind(5);
    for _ in 0..5 {
        assert!(matches!(
            g.next_id(),
            Err(SnowflakeError::ClockMovedBackwards { .. })
        ));
        clock.advance(1);
    }
    // Back on the last ID's millisecond: continue its sequence, never restart it.
    let id = g.next_id().unwrap();
    assert_eq!(decompose(id).sequence, 3);
    assert!(seen.insert(id));
}

/// Bug: after a millisecond with several IDs, the next millisecond keeps
/// counting the old sequence instead of restarting at 0 (wasting the
/// sequence space and making IDs harder to read).
#[test]
fn regression_new_millisecond_does_not_reset_sequence() {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 10));
    let mut g = snowflake(&clock);
    for _ in 0..3 {
        g.next_id().unwrap();
    }
    clock.advance(1);
    assert_eq!(decompose(g.next_id().unwrap()).sequence, 0);
}

/// Bug: worker numbers above 31 are masked to 5 bits, so worker 33 silently
/// becomes worker 1 and duplicates its IDs.
#[test]
fn regression_out_of_range_worker_is_masked_into_another_worker() {
    let clock: Arc<dyn Clock> = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS));
    assert_eq!(
        Snowflake::new(clock.clone(), TUTORIAL_EPOCH_MS, 1, 33).unwrap_err(),
        SnowflakeError::InvalidNode {
            datacenter: 1,
            worker: 33
        }
    );
    assert!(Snowflake::new(clock, TUTORIAL_EPOCH_MS, 32, 1).is_err());
}

/// Bug: a clock before the custom epoch underflows (u64 wrap) into a huge
/// timestamp instead of being refused.
#[test]
fn regression_clock_before_epoch_underflows() {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS - 1));
    let mut g = snowflake(&clock);
    assert!(matches!(
        g.next_id(),
        Err(SnowflakeError::BeforeEpoch { .. })
    ));
}

/// Bug: 64-bit IDs sent as JSON numbers lose precision in JavaScript
/// (doubles hold integers exactly only up to 2^53). The service must send
/// them as strings.
#[test]
fn regression_ids_above_2_pow_53_sent_as_json_numbers() {
    // 2^53 / 2^22 = 2^31 ms: Snowflake IDs pass 2^53 about 24.9 days after
    // the epoch, so every real deployment hits this.
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + (1 << 31)));
    let mut g = snowflake(&clock);
    g.next_id().unwrap();
    let id = g.next_id().unwrap(); // sequence 1: an odd number
    assert!(id > 1 << 53);
    assert!((id as f64) as u64 != id, "a double cannot hold this ID");
    assert_eq!(json_string(&id.to_string()), format!("\"{id}\""));
}

/// Bug: the UUID v7 timestamp is written over the version nibble or the
/// variant bits are left random, so other libraries reject the UUID.
#[test]
fn regression_uuid_version_and_variant_bits_overwritten() {
    let mut rng = SplitMix64::new(0);
    for ms in [0u64, 1, TUTORIAL_EPOCH_MS, (1 << 48) - 1] {
        let u = Uuid::new_v7(ms, &mut rng);
        assert_eq!(
            (u.version(), u.is_rfc_variant(), u.timestamp_ms()),
            (7, true, Some(ms))
        );
        let text = u.to_string();
        assert_eq!(&text[14..15], "7");
        assert!(matches!(&text[19..20], "8" | "9" | "a" | "b"));
    }
    let v4 = Uuid::new_v4(&mut rng);
    assert_eq!(
        (v4.version(), v4.is_rfc_variant(), v4.timestamp_ms()),
        (4, true, None)
    );
}

/// Bug: monotonic ULIDs add one to the random part without checking for
/// overflow, so the 2^80-th ULID in a millisecond wraps into the timestamp
/// bits (or back to a smaller value).
#[test]
fn regression_ulid_increment_overflows_into_the_timestamp() {
    struct MaxRng;
    impl Rng for MaxRng {
        fn next_u64(&mut self) -> u64 {
            u64::MAX
        }
    }
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS));
    let mut g = MonotonicUlid::new(clock.clone(), Box::new(MaxRng));
    let first = g.next().unwrap();
    assert_eq!(first.random(), (1u128 << 80) - 1);
    assert_eq!(g.next(), Err(UlidError::RandomOverflow));
    clock.advance(1);
    assert!(g.next().unwrap() > first, "a new millisecond works again");
}

/// Bug: when the clock steps back, a monotonic ULID generator starts a new
/// random part at the earlier time, producing a ULID that sorts before the
/// previous one.
#[test]
fn regression_ulid_clock_step_back_breaks_ordering() {
    let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 100));
    let mut g = MonotonicUlid::new(clock.clone(), Box::new(SplitMix64::new(1)));
    let a = g.next().unwrap();
    clock.rewind(50);
    let b = g.next().unwrap();
    assert!(b > a);
    assert_eq!(b.timestamp_ms(), a.timestamp_ms());
}

/// Bug: ULID parsing accepts a first character above '7', silently dropping
/// the top bits of a 130-bit value; and rejects Crockford's aliases.
#[test]
fn regression_ulid_parse_overflow_and_aliases() {
    assert_eq!(
        Ulid::parse("80000000000000000000000000"),
        Err(UlidError::Overflow)
    );
    assert!(Ulid::parse("7ZZZZZZZZZZZZZZZZZZZZZZZZZ").is_ok());
    let canonical = Ulid::parse("01ARZ3NDEKTSV4RRFFQ69G5FAV").unwrap();
    assert_eq!(
        Ulid::parse("01arz3ndektsv4rrffq69g5fav").unwrap(),
        canonical
    );
    assert_eq!(
        Ulid::parse("O1ARZ3NDEKTSV4RRFFQ69G5FAV").unwrap(),
        canonical,
        "O reads as 0"
    );
    assert_eq!(
        Ulid::parse("01ARZ3NDEKTSV4RRFFQ69G5FAU"),
        Err(UlidError::InvalidChar(25)),
        "U is excluded"
    );
}

/// Bug: when one ticket server is down, the client retries the same server
/// forever (or both servers start handing out the same parity).
#[test]
fn regression_failover_keeps_each_servers_parity() {
    let mut pair = TicketPair::new();
    pair.set_up("A", false);
    let tickets: Vec<u64> = (0..4).map(|_| pair.next_ticket().unwrap()).collect();
    assert_eq!(tickets, vec![2, 4, 6, 8], "B covers alone, still even");
    pair.set_up("A", true);
    pair.set_up("B", false);
    assert_eq!(pair.next_ticket().unwrap(), 1, "A resumes its odd numbers");
    pair.set_up("A", false);
    assert_eq!(pair.next_ticket(), Err(TicketError::AllUnavailable));
}

/// Bug: a client restarts and reuses the start of the segment it had
/// cached (for example by remembering "next" instead of asking the server),
/// issuing duplicates.
#[test]
fn regression_restart_reuses_cached_segment() {
    let mut a = SegmentAllocator::new(TicketPair::new(), 100, 0).unwrap();
    let before: HashSet<u64> = (0..10).map(|_| a.next_id().unwrap()).collect();
    a.restart();
    let after: HashSet<u64> = (0..10).map(|_| a.next_id().unwrap()).collect();
    assert!(before.is_disjoint(&after));
    assert_eq!(
        after.iter().min(),
        Some(&2),
        "the next segment comes from B"
    );
}

/// Bug: a segment size of zero loops forever fetching empty segments.
#[test]
fn regression_zero_segment_size_loops_forever() {
    assert_eq!(
        SegmentAllocator::new(TicketPair::new(), 0, 0).unwrap_err(),
        TicketError::EmptySegment
    );
    assert_eq!(
        TicketPair::new().allocate(0).unwrap_err(),
        TicketError::EmptySegment
    );
}
