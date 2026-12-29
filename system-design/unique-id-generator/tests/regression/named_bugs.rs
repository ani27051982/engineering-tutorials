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

// ---------------------------------------------------------------------------
// Running it at scale
// ---------------------------------------------------------------------------

mod scale {
    use idgen::clock::{Clock, FakeClock};
    use idgen::fleet::{Fleet, FleetConfig, Policy};
    use idgen::lease::LeaseStore;
    use idgen::node::{IdNode, Layout, NodeError, Rollback, MAX_VALID_FROM_WAIT_MS};
    use idgen::snowflake::{Snowflake, SnowflakeError, TUTORIAL_EPOCH_MS};
    use std::collections::HashSet;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::Arc;

    const T0: u64 = TUTORIAL_EPOCH_MS + 86_400_000;

    fn fleet_cfg(policy: Policy) -> FleetConfig {
        FleetConfig {
            layout: Layout::SNOWFLAKE,
            epoch_ms: TUTORIAL_EPOCH_MS,
            strategy: Rollback::Wait { max_ms: 10 },
            ttl_ms: 10_000,
            policy,
            request_cost_us: 20,
            id_cost_us: 1,
        }
    }

    /// Bug: the lease was checked against the wall clock *before* the
    /// generator ran, so a holder that paused between the check and the
    /// ID went on issuing after its lease had passed to someone else.
    /// The fence must be on the timestamp the ID carries.
    #[test]
    fn regression_paused_holder_issues_after_its_lease_passed_on() {
        let mut store = LeaseStore::new(4, 1_000);
        let la = store.acquire("a", T0).unwrap();
        let clock = Arc::new(FakeClock::new(T0 + 999));
        let mut a = IdNode::new(
            clock.clone(),
            TUTORIAL_EPOCH_MS,
            Layout::SNOWFLAKE,
            0,
            la.worker,
            Rollback::Refuse,
        )
        .unwrap();
        a.assign(la.worker, la.valid_from_ms, la.expires_ms)
            .unwrap();
        assert!(a.next_id().is_ok());
        clock.set(T0 + 1_000); // the pause ends exactly at the expiry
        assert_eq!(
            a.next_id(),
            Err(NodeError::LeaseExpired {
                ts_ms: T0 + 1_000,
                expires_ms: T0 + 1_000
            })
        );
    }

    /// Bug: a borrowed (logical) timestamp ran past the lease's expiry while
    /// the wall clock was still inside it, overlapping the next holder.
    #[test]
    fn regression_borrowed_timestamp_crosses_the_lease_expiry() {
        let clock = Arc::new(FakeClock::new(T0 + 10));
        let l = Layout::new(41, 5, 12, 5).unwrap(); // 32 IDs per ms
        let mut n = IdNode::new(
            clock.clone(),
            TUTORIAL_EPOCH_MS,
            l,
            0,
            1,
            Rollback::Borrow { max_ahead_ms: 100 },
        )
        .unwrap();
        n.assign(1, T0, T0 + 12).unwrap();
        n.next_id().unwrap();
        clock.rewind(5); // wall clock at T0 + 5, well inside the lease
        let mut last = Ok(0);
        for _ in 0..100 {
            last = n.next_id();
            if last.is_err() {
                break;
            }
        }
        assert!(matches!(last, Err(NodeError::LeaseExpired { ts_ms, .. }) if ts_ms == T0 + 12));
    }

    /// Bug: worker numbers were claimed by reading a replica and writing
    /// blindly; two processes got the same number. Claims must be a
    /// compare-and-set on the leader.
    #[test]
    fn regression_stale_replica_grants_one_worker_twice() {
        let mut s = LeaseStore::new(8, 1_000);
        let view = s.snapshot();
        let a = s.claim_from_snapshot(&view, "a", T0).unwrap();
        let b = s.claim_from_snapshot(&view, "b", T0).unwrap();
        assert_eq!(a.worker, b.worker, "the anomaly the stale path allows");
        let mut s = LeaseStore::new(8, 1_000);
        let a = s.acquire("a", T0).unwrap();
        let b = s.acquire("b", T0).unwrap();
        assert_ne!(a.worker, b.worker, "the compare-and-set path");
    }

    /// Bug: a released worker number was handed out with no fence, so the
    /// next holder (whose clock was 3 ms behind) reissued the old holder's
    /// last IDs.
    #[test]
    fn regression_released_worker_reissues_the_old_holders_last_ids() {
        let mut s = LeaseStore::new(1, 60_000);
        let ca = Arc::new(FakeClock::new(T0 + 100));
        let la = s.acquire("a", T0).unwrap();
        let mut a = IdNode::new(
            ca.clone(),
            TUTORIAL_EPOCH_MS,
            Layout::SNOWFLAKE,
            0,
            0,
            Rollback::Refuse,
        )
        .unwrap();
        a.assign(0, la.valid_from_ms, la.expires_ms).unwrap();
        let old: HashSet<u64> = (0..10).map(|_| a.next_id().unwrap()).collect();
        s.release(&la, a.issued_below_ms().unwrap()).unwrap();
        let lb = s.acquire("b", T0 + 100).unwrap();
        assert_eq!(lb.valid_from_ms, T0 + 101);
        let cb = Arc::new(FakeClock::new(T0 + 97)); // b's clock is behind
        let mut b = IdNode::new(
            cb,
            TUTORIAL_EPOCH_MS,
            Layout::SNOWFLAKE,
            0,
            0,
            Rollback::Refuse,
        )
        .unwrap();
        b.assign(0, lb.valid_from_ms, lb.expires_ms).unwrap();
        for _ in 0..10 {
            assert!(!old.contains(&b.next_id().unwrap()));
        }
    }

    /// Bug: the round-robin turn counter was shared by all datacenters, so
    /// with clients alternating between two datacenters each one only ever
    /// used half its nodes.
    #[test]
    fn regression_round_robin_counter_shared_across_datacenters() {
        let mut f = Fleet::new(fleet_cfg(Policy::RoundRobin), &[4, 4], T0).unwrap();
        let mut used = HashSet::new();
        for k in 0..16u64 {
            used.insert(f.route((k % 2) as usize, k, T0 * 1_000, &[]).unwrap());
        }
        assert_eq!(used.len(), 8, "every node of both datacenters gets turns");
    }

    /// Bug: least-loaded routing broke ties by taking the first node, so at
    /// low load one node took all the traffic and the rest stayed idle.
    #[test]
    fn regression_least_loaded_ties_always_pick_the_first_node() {
        let c = fleet_cfg(Policy::LeastLoaded);
        let mut f = Fleet::new(c, &[4], T0).unwrap();
        for k in 0..40u64 {
            let at = T0 * 1_000 + k * 1_000; // one request per ms: every node idle
            let n = f.route(0, k, at, &[]).unwrap();
            f.node_mut(n).serve(at, 1, &c);
        }
        assert!(f.nodes().all(|n| n.served == 10), "ties rotate");
    }

    /// Bug: the "wait" strategy slept through any clock step, so a 10
    /// minute NTP correction hung the node for 10 minutes. It must refuse
    /// steps longer than its limit.
    #[test]
    fn regression_wait_strategy_hangs_on_a_long_clock_step() {
        let clock = Arc::new(FakeClock::new(T0));
        let mut n = IdNode::new(
            clock.clone(),
            TUTORIAL_EPOCH_MS,
            Layout::SNOWFLAKE,
            0,
            0,
            Rollback::Wait { max_ms: 10 },
        )
        .unwrap();
        n.next_id().unwrap();
        clock.rewind(600_000);
        assert!(matches!(
            n.next_id(),
            Err(NodeError::ClockMovedBackwards { .. })
        ));
        assert_eq!(clock.slept_ms(), 0);
    }

    /// A clock that steps back by `step` ms in the middle of the first
    /// sleep, once `armed`.
    struct StepsBackAsleep {
        clock: FakeClock,
        step: u64,
        armed: AtomicBool,
    }

    impl Clock for StepsBackAsleep {
        fn now_ms(&self) -> u64 {
            self.clock.now_ms()
        }
        fn sleep_ms(&self, ms: u64) {
            self.clock.sleep_ms(ms);
            if self.armed.swap(false, Ordering::SeqCst) {
                self.clock.rewind(self.step);
            }
            assert!(self.clock.slept_ms() < 2_000, "asleep for the whole step");
        }
    }

    fn steps_back_asleep(step: u64) -> Arc<StepsBackAsleep> {
        Arc::new(StepsBackAsleep {
            clock: FakeClock::new(T0),
            step,
            armed: AtomicBool::new(true),
        })
    }

    /// Bug: with the sequence used up the generator slept until the clock
    /// had passed the last millisecond. When the clock stepped back during
    /// that wait it slept through the whole step, however long, and with it
    /// every request behind the same lock.
    #[test]
    fn regression_step_back_while_waiting_for_the_next_ms_hangs_snowflake() {
        let clock = steps_back_asleep(600_000);
        let mut g = Snowflake::new(clock.clone(), TUTORIAL_EPOCH_MS, 0, 0).unwrap();
        let mut seen = HashSet::new();
        for _ in 0..4_096 {
            seen.insert(g.next_id().unwrap());
        }
        for _ in 0..3 {
            assert!(matches!(
                g.next_id(),
                Err(SnowflakeError::ClockMovedBackwards { .. })
            ));
        }
        assert_eq!(clock.clock.slept_ms(), 1);
        // Back at the very millisecond that is used up: wait for the next.
        clock.clock.set(T0);
        assert!(seen.insert(g.next_id().unwrap()));
        assert_eq!(seen.len(), 4_097);
    }

    /// The same bug in the fleet's node: every strategy must treat a step
    /// during that wait like any other step.
    #[test]
    fn regression_step_back_while_waiting_for_the_next_ms_ignores_the_strategy() {
        for (strategy, step, ok, slept) in [
            (Rollback::Refuse, 600_000, false, 1),
            (Rollback::Wait { max_ms: 10 }, 600_000, false, 1),
            // 1 ms asleep, 4 ms back to T0, 1 ms to the next one.
            (Rollback::Wait { max_ms: 10 }, 5, true, 6),
            (Rollback::Borrow { max_ahead_ms: 10 }, 5, true, 1),
            (Rollback::Borrow { max_ahead_ms: 10 }, 600_000, false, 1),
            (Rollback::SpareWorker, 600_000, true, 1),
        ] {
            let clock = steps_back_asleep(step);
            let mut n = IdNode::new(
                clock.clone(),
                TUTORIAL_EPOCH_MS,
                Layout::SNOWFLAKE,
                0,
                0,
                strategy,
            )
            .unwrap()
            .with_spares(vec![5])
            .unwrap();
            let mut seen = HashSet::new();
            for _ in 0..4_096 {
                seen.insert(n.next_id().unwrap());
            }
            let next = n.next_id();
            assert_eq!(next.is_ok(), ok, "{strategy:?}, {step} ms: {next:?}");
            assert!(next.map_or(true, |id| seen.insert(id)), "{strategy:?}");
            assert_eq!(clock.clock.slept_ms(), slept, "{strategy:?}, {step} ms");
            assert_eq!(n.stats().rollback_events, 1);
        }
    }

    /// Bug: the bounded waits had the same hole. A clock that steps back
    /// (again) while the node sleeps through a short step, or while it waits
    /// for its lease to start, kept it asleep beyond the bound.
    #[test]
    fn regression_a_second_step_during_a_bounded_wait_hangs_the_node() {
        let new = |clock: &Arc<StepsBackAsleep>| {
            IdNode::new(
                clock.clone(),
                TUTORIAL_EPOCH_MS,
                Layout::SNOWFLAKE,
                0,
                0,
                Rollback::Wait { max_ms: 10 },
            )
            .unwrap()
        };
        let clock = steps_back_asleep(600_000);
        let mut n = new(&clock);
        n.next_id().unwrap();
        clock.clock.rewind(5);
        assert!(matches!(
            n.next_id(),
            Err(NodeError::ClockMovedBackwards { .. })
        ));
        assert_eq!(clock.clock.slept_ms(), 10);

        let clock = steps_back_asleep(600_000);
        let mut n = new(&clock);
        n.assign(0, T0 + 3, T0 + 1_000).unwrap();
        assert!(matches!(n.next_id(), Err(NodeError::NotYetValid { .. })));
        assert_eq!(clock.clock.slept_ms(), MAX_VALID_FROM_WAIT_MS);
    }

    /// Bug: when the clock fell behind the epoch during a wait, the node
    /// returned the error without counting the refusal.
    #[test]
    fn regression_clock_before_the_epoch_during_a_wait_is_not_counted() {
        for (ids, rewind, valid_from) in [(4_096, 0, 0), (1, 5, 0), (0, 0, T0 + 3)] {
            let clock = steps_back_asleep(T0 - TUTORIAL_EPOCH_MS + 1_000);
            let mut n = IdNode::new(
                clock.clone(),
                TUTORIAL_EPOCH_MS,
                Layout::SNOWFLAKE,
                0,
                0,
                Rollback::Wait { max_ms: 10 },
            )
            .unwrap();
            for _ in 0..ids {
                n.next_id().unwrap();
            }
            clock.clock.rewind(rewind);
            n.assign(0, valid_from, T0 + 1_000).unwrap();
            assert_eq!(n.next_id(), Err(NodeError::BeforeEpoch));
            assert_eq!((n.stats().issued, n.stats().refused), (ids, 1));
        }
    }

    /// Bug: a node on a spare number went back to its leased number at the
    /// next renewal, forgot that number's history and, with the clock still
    /// behind, issued the same IDs again.
    #[test]
    fn regression_renewal_sends_a_node_on_a_spare_back_to_its_old_number() {
        let clock = Arc::new(FakeClock::new(T0 + 100));
        let mut n = leased_with_spare(&clock);
        let mut seen = HashSet::new();
        for step in [0, 100] {
            clock.rewind(step);
            for _ in 0..50 {
                assert!(seen.insert(n.next_id().unwrap()));
                clock.advance(1);
            }
            n.assign(3, T0, T0 + 20_000).unwrap(); // the renewal
        }
        for _ in 0..50 {
            assert!(seen.insert(n.next_id().unwrap()), "repeated an ID");
            clock.advance(1);
        }
        assert_eq!(n.worker(), 5, "it stays on the spare");
        // Another number, or a new lease on the old one after losing it, is
        // a fresh start.
        n.lose_lease();
        n.assign(3, T0 + 20_000, T0 + 30_000).unwrap();
        assert_eq!((n.worker(), n.issued_below_ms()), (3, None));
    }

    /// Bug: on release the node reported the spare's last timestamp for its
    /// leased number. The clock was behind, so the next holder of that number
    /// started too early and repeated the old holder's IDs.
    #[test]
    fn regression_release_after_a_spare_switch_reports_the_wrong_history() {
        let clock = Arc::new(FakeClock::new(T0 + 100));
        let mut n = leased_with_spare(&clock);
        n.next_id().unwrap();
        clock.rewind(60);
        n.next_id().unwrap(); // on the spare, at T0 + 40
        assert_eq!(n.worker(), 5);
        assert_eq!(n.issued_below_ms(), Some(T0 + 101));
    }

    fn leased_with_spare(clock: &Arc<FakeClock>) -> IdNode {
        let mut n = IdNode::new(
            clock.clone(),
            TUTORIAL_EPOCH_MS,
            Layout::SNOWFLAKE,
            0,
            3,
            Rollback::SpareWorker,
        )
        .unwrap()
        .with_spares(vec![5])
        .unwrap();
        n.assign(3, T0, T0 + 10_000).unwrap();
        n
    }

    /// Bug: a spare worker number went back on the list after use, so a
    /// second clock step switched to it again and repeated its IDs.
    #[test]
    fn regression_spare_worker_reused_after_a_second_step() {
        let clock = Arc::new(FakeClock::new(T0));
        let mut n = IdNode::new(
            clock.clone(),
            TUTORIAL_EPOCH_MS,
            Layout::SNOWFLAKE,
            0,
            0,
            Rollback::SpareWorker,
        )
        .unwrap()
        .with_spares(vec![5])
        .unwrap();
        let mut seen = HashSet::new();
        seen.insert(n.next_id().unwrap());
        clock.rewind(3);
        seen.insert(n.next_id().unwrap()); // switches to worker 5
        clock.rewind(3);
        assert!(n.next_id().is_err(), "no spare left: refuse, never reuse");
        assert_eq!((n.worker(), seen.len()), (5, 2));
    }
}

mod observability {
    use idgen::clock::FakeClock;
    use idgen::http::Request;
    use idgen::rng::{Rng, SplitMix64};
    use idgen::server::{IdService, ServiceConfig};
    use idgen::snowflake::TUTORIAL_EPOCH_MS;
    use std::sync::Arc;

    fn get(s: &IdService, path: &str) -> u16 {
        s.handle(&Request {
            method: "GET".into(),
            path: path.into(),
            query: vec![],
            headers: vec![],
            body: vec![],
        })
        .status
    }

    fn service(clock: Arc<FakeClock>) -> IdService {
        IdService::new(ServiceConfig {
            clock,
            rng: Box::new(|| Box::new(SplitMix64::new(1)) as Box<dyn Rng>),
            epoch_ms: TUTORIAL_EPOCH_MS,
            datacenter: 0,
            worker: 0,
            segment_size: 10,
        })
        .unwrap()
    }

    /// Bug: every refused call during one clock step counted as a new
    /// rollback event, so one NTP step looked like hundreds and paged.
    #[test]
    fn regression_one_clock_step_counted_as_many_rollback_events() {
        let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS + 1_000));
        let s = service(clock.clone());
        get(&s, "/snowflake");
        clock.rewind(100);
        for _ in 0..50 {
            assert_eq!(get(&s, "/snowflake"), 503);
        }
        assert_eq!(s.metrics().clock_rollbacks.get(), 1);
        assert_eq!(s.metrics().clock_rollback_refusals.get(), 50);
    }

    /// Bug: the request path was used as a metric label, so a scanner
    /// requesting random paths created unbounded time series.
    #[test]
    fn regression_random_paths_create_unbounded_metric_labels() {
        let s = service(Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS)));
        for i in 0..100 {
            get(&s, &format!("/scan/{i}"));
        }
        let text = s.render_metrics();
        let series = text
            .lines()
            .filter(|l| l.starts_with("idgen_requests_total{"))
            .count();
        assert_eq!(series, 1);
        assert!(text.contains("idgen_requests_total{endpoint=\"other\",status=\"404\"} 100\n"));
    }
}
