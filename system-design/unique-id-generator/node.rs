//! A production-shaped Snowflake node: a configurable bit layout, a choice
//! of clock-rollback strategy, a lease fence on the worker number, and
//! counters for everything that made it wait or refuse.
//!
//! [`crate::snowflake::Snowflake`] is the textbook generator (fixed
//! 41/5/5/12 layout, refuse on a clock step). [`IdNode`] is what a fleet
//! runs. With [`Layout::SNOWFLAKE`], [`Rollback::Refuse`] and no lease it
//! issues exactly the same IDs (a unit test checks this), and it adds:
//!
//! * **[`Layout`]**: how the 63 bits are split. The sequence bits set the
//!   per-node ceiling (2^bits IDs per millisecond); the worker bits set how
//!   many nodes a datacenter can run. Twitter's 12/5/5 is one choice;
//!   Sonyflake, Discord and Instagram made others.
//! * **[`Rollback`]**: what to do when the clock reads earlier than the
//!   last ID's millisecond: refuse, wait (bounded), keep counting on the
//!   last millisecond as a logical clock (bounded), or switch to a spare
//!   worker number whose history is empty.
//! * **A lease window**: a node that got its worker number from a lease
//!   ([`crate::lease`]) may only issue IDs whose *timestamp* is inside
//!   `[valid_from, expires)`. The store gives the same number to the next
//!   holder with `valid_from` = the old `expires`, so the two holders'
//!   timestamps cannot overlap even if the old one wakes from a long GC
//!   pause and carries on: the ID's own timestamp is the fencing token.
//!
//! Author: Animesh Kumar Dubey

use crate::clock::Clock;
use crate::snowflake::SnowflakeParts;
use std::fmt;
use std::sync::Arc;

/// How the 63 usable bits of an ID are split (the sign bit stays 0).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Layout {
    /// Milliseconds since the epoch.
    pub timestamp_bits: u32,
    /// Datacenter number.
    pub datacenter_bits: u32,
    /// Worker number inside a datacenter.
    pub worker_bits: u32,
    /// Counter inside one millisecond.
    pub sequence_bits: u32,
}

impl Layout {
    /// Twitter's split: 41 / 5 / 5 / 12 (32 datacenters x 32 workers,
    /// 4,096 IDs per ms per worker).
    pub const SNOWFLAKE: Layout = Layout {
        timestamp_bits: 41,
        datacenter_bits: 5,
        worker_bits: 5,
        sequence_bits: 12,
    };

    /// The split the load test uses: 41 / 5 / 9 / 8. Four bits move from the
    /// sequence to the worker: 512 workers per datacenter, 256 IDs per ms
    /// each. Small enough that a burst visibly exhausts a node.
    pub const WIDE_FLEET: Layout = Layout {
        timestamp_bits: 41,
        datacenter_bits: 5,
        worker_bits: 9,
        sequence_bits: 8,
    };

    /// A layout; the four fields must add up to 63 and the sequence must
    /// have at least one bit.
    pub fn new(
        timestamp_bits: u32,
        datacenter_bits: u32,
        worker_bits: u32,
        sequence_bits: u32,
    ) -> Result<Layout, NodeError> {
        let l = Layout {
            timestamp_bits,
            datacenter_bits,
            worker_bits,
            sequence_bits,
        };
        if timestamp_bits + datacenter_bits + worker_bits + sequence_bits != 63
            || sequence_bits == 0
            || timestamp_bits < 32
        {
            return Err(NodeError::InvalidLayout(l));
        }
        Ok(l)
    }

    /// IDs one node can issue per millisecond: 2^sequence_bits.
    pub fn ids_per_ms(&self) -> u64 {
        1 << self.sequence_bits
    }
    /// Largest sequence number.
    pub fn max_sequence(&self) -> u64 {
        self.ids_per_ms() - 1
    }
    /// Largest worker number.
    pub fn max_worker(&self) -> u64 {
        (1 << self.worker_bits) - 1
    }
    /// Largest datacenter number.
    pub fn max_datacenter(&self) -> u64 {
        (1 << self.datacenter_bits) - 1
    }
    /// Largest timestamp (ms since the epoch).
    pub fn max_timestamp(&self) -> u64 {
        (1 << self.timestamp_bits) - 1
    }
    /// Years the timestamp field lasts from the epoch.
    pub fn lifetime_years(&self) -> f64 {
        (self.max_timestamp() + 1) as f64 / 1000.0 / 86_400.0 / 365.25
    }

    /// Pack the fields into an ID.
    pub fn compose(&self, p: &SnowflakeParts) -> u64 {
        let ws = self.sequence_bits;
        let ds = ws + self.worker_bits;
        let ts = ds + self.datacenter_bits;
        (p.timestamp_ms & self.max_timestamp()) << ts
            | (p.datacenter & self.max_datacenter()) << ds
            | (p.worker & self.max_worker()) << ws
            | (p.sequence & self.max_sequence())
    }

    /// Split an ID into its fields.
    pub fn decompose(&self, id: u64) -> SnowflakeParts {
        let ws = self.sequence_bits;
        let ds = ws + self.worker_bits;
        let ts = ds + self.datacenter_bits;
        SnowflakeParts {
            timestamp_ms: (id >> ts) & self.max_timestamp(),
            datacenter: (id >> ds) & self.max_datacenter(),
            worker: (id >> ws) & self.max_worker(),
            sequence: id & self.max_sequence(),
        }
    }
}

/// What a node does when its clock reads earlier than its last ID.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Rollback {
    /// Refuse until the clock catches up (the caller retries elsewhere).
    /// Never wrong, but the node is down for the length of the step.
    Refuse,
    /// Sleep until the clock catches up, if that is at most `max_ms`;
    /// refuse a longer step. Small NTP slews cost a little latency.
    Wait {
        /// Longest step to sleep through.
        max_ms: u64,
    },
    /// Keep the last millisecond as a logical clock: the sequence keeps
    /// counting, and when it runs out the timestamp moves one millisecond
    /// *ahead of* the wall clock. Allowed while the IDs run at most
    /// `max_ahead_ms` ahead; after that, refuse. No waiting, but the
    /// timestamps no longer tell the true time during the step.
    Borrow {
        /// How far ahead of the wall clock the timestamps may run.
        max_ahead_ms: u64,
    },
    /// Switch to a spare worker number that has never issued an ID, so no
    /// history can collide, and stay on it. Spares are used up; with none
    /// left, refuse. The node's lease covers its first number only, so a
    /// spare must belong to this node alone (set aside for it, or leased
    /// for as long as the node runs). Issuing still stops when the lease
    /// ends, on a spare too.
    SpareWorker,
}

impl Rollback {
    /// A short name for tables.
    pub fn name(&self) -> String {
        match self {
            Rollback::Refuse => "refuse".into(),
            Rollback::Wait { max_ms } => format!("wait (up to {max_ms} ms)"),
            Rollback::Borrow { max_ahead_ms } => format!("borrow (up to {max_ahead_ms} ms ahead)"),
            Rollback::SpareWorker => "spare worker id".into(),
        }
    }
}

/// Why a node did not issue an ID.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum NodeError {
    /// The fields do not add up to 63 bits.
    InvalidLayout(Layout),
    /// A datacenter or worker number too wide for the layout.
    InvalidNode {
        /// Datacenter number given.
        datacenter: u64,
        /// Worker number given.
        worker: u64,
    },
    /// The clock stepped back and the strategy refused.
    ClockMovedBackwards {
        /// Unix ms of the last ID.
        last_ms: u64,
        /// Unix ms the clock reads.
        now_ms: u64,
    },
    /// The clock reads before the epoch.
    BeforeEpoch,
    /// The timestamp field is exhausted.
    TimestampOverflow,
    /// The node holds no lease on a worker number (lost or never granted).
    NoLease,
    /// The ID's timestamp would be at or after the lease's expiry; the next
    /// holder of this worker number may already be issuing from there.
    LeaseExpired {
        /// Unix ms the ID would carry.
        ts_ms: u64,
        /// Unix ms the lease ends.
        expires_ms: u64,
    },
    /// The lease starts later than the clock reads by more than a second.
    NotYetValid {
        /// Unix ms the clock reads.
        now_ms: u64,
        /// Unix ms the lease starts.
        valid_from_ms: u64,
    },
}

impl fmt::Display for NodeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            NodeError::InvalidLayout(l) => write!(f, "layout {l:?} must use 63 bits"),
            NodeError::InvalidNode { datacenter, worker } => {
                write!(
                    f,
                    "datacenter {datacenter} / worker {worker} do not fit the layout"
                )
            }
            NodeError::ClockMovedBackwards { last_ms, now_ms } => write!(
                f,
                "clock moved backwards by {} ms; refusing to generate",
                last_ms - now_ms
            ),
            NodeError::BeforeEpoch => write!(f, "clock is before the epoch"),
            NodeError::TimestampOverflow => write!(f, "timestamp field exhausted"),
            NodeError::NoLease => write!(f, "no lease on a worker number"),
            NodeError::LeaseExpired { ts_ms, expires_ms } => {
                write!(f, "lease expired at {expires_ms}, id would carry {ts_ms}")
            }
            NodeError::NotYetValid {
                now_ms,
                valid_from_ms,
            } => write!(f, "lease starts at {valid_from_ms}, clock reads {now_ms}"),
        }
    }
}

impl std::error::Error for NodeError {}

/// Where the node's right to its worker number comes from.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum LeaseWindow {
    /// A fixed number from configuration (no fence).
    Static,
    /// A lease: IDs must carry a timestamp in `[valid_from_ms, expires_ms)`
    /// (Unix ms).
    Held {
        /// First Unix ms this holder may put in an ID.
        valid_from_ms: u64,
        /// First Unix ms it may not.
        expires_ms: u64,
    },
    /// The lease was lost (fenced off by the store).
    Lost,
}

/// What a node did, for metrics and the load test.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct NodeStats {
    /// IDs issued.
    pub issued: u64,
    /// Calls refused (any error).
    pub refused: u64,
    /// Times a millisecond's sequence ran out.
    pub exhaustion_waits: u64,
    /// Milliseconds slept because of that.
    pub exhaustion_wait_ms: u64,
    /// Clock steps backwards seen (one per step, not per call).
    pub rollback_events: u64,
    /// Milliseconds slept through steps ([`Rollback::Wait`]).
    pub rollback_wait_ms: u64,
    /// IDs issued with a logical timestamp ([`Rollback::Borrow`]).
    pub borrowed_ids: u64,
    /// Furthest the timestamps ran ahead of the wall clock.
    pub max_ahead_ms: u64,
    /// Switches to a spare worker number.
    pub spare_switches: u64,
    /// Calls refused by the lease fence.
    pub lease_refusals: u64,
}

/// A Snowflake generator with a configurable layout, rollback strategy and
/// lease fence. One per process; `next_id` takes `&mut self`, so threads
/// share it behind a `Mutex`.
pub struct IdNode {
    clock: Arc<dyn Clock>,
    epoch_ms: u64,
    layout: Layout,
    datacenter: u64,
    worker: u64,
    spares: Vec<u64>,
    strategy: Rollback,
    lease: LeaseWindow,
    last_ms: Option<u64>,
    sequence: u64,
    /// Set while on a spare: the number the lease is for, and its last ms.
    parked: Option<(u64, Option<u64>)>,
    in_rollback: bool,
    stats: NodeStats,
}

impl fmt::Debug for IdNode {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("IdNode")
            .field("datacenter", &self.datacenter)
            .field("worker", &self.worker)
            .field("strategy", &self.strategy)
            .field("lease", &self.lease)
            .field("last_ms", &self.last_ms)
            .finish()
    }
}

/// Longest a node sleeps for a lease that starts in the future.
pub const MAX_VALID_FROM_WAIT_MS: u64 = 1_000;

impl IdNode {
    /// A node with a static worker number (no lease).
    pub fn new(
        clock: Arc<dyn Clock>,
        epoch_ms: u64,
        layout: Layout,
        datacenter: u64,
        worker: u64,
        strategy: Rollback,
    ) -> Result<IdNode, NodeError> {
        let layout = Layout::new(
            layout.timestamp_bits,
            layout.datacenter_bits,
            layout.worker_bits,
            layout.sequence_bits,
        )?;
        if datacenter > layout.max_datacenter() || worker > layout.max_worker() {
            return Err(NodeError::InvalidNode { datacenter, worker });
        }
        Ok(IdNode {
            clock,
            epoch_ms,
            layout,
            datacenter,
            worker,
            spares: Vec::new(),
            strategy,
            lease: LeaseWindow::Static,
            last_ms: None,
            sequence: 0,
            parked: None,
            in_rollback: false,
            stats: NodeStats::default(),
        })
    }

    /// Give the node spare worker numbers for [`Rollback::SpareWorker`]
    /// (used from the end of the list). No other node may use them.
    pub fn with_spares(mut self, spares: Vec<u64>) -> Result<IdNode, NodeError> {
        if let Some(&w) = spares.iter().find(|&&w| w > self.layout.max_worker()) {
            return Err(NodeError::InvalidNode {
                datacenter: self.datacenter,
                worker: w,
            });
        }
        self.spares = spares;
        Ok(self)
    }

    /// Take a (new or renewed) lease. A different worker number starts a
    /// fresh history; the same number keeps it. A node that has switched to
    /// a spare stays there when its own number is renewed: the clock may
    /// still be behind that number's last ID.
    pub fn assign(
        &mut self,
        worker: u64,
        valid_from_ms: u64,
        expires_ms: u64,
    ) -> Result<(), NodeError> {
        if worker > self.layout.max_worker() {
            return Err(NodeError::InvalidNode {
                datacenter: self.datacenter,
                worker,
            });
        }
        let leased = self.parked.map_or(self.worker, |(w, _)| w);
        if worker != leased || self.lease == LeaseWindow::Lost {
            self.last_ms = None;
            self.sequence = 0;
            self.parked = None;
            self.worker = worker;
        }
        self.lease = LeaseWindow::Held {
            valid_from_ms,
            expires_ms,
        };
        Ok(())
    }

    /// The store fenced this node off: stop issuing until a new lease.
    pub fn lose_lease(&mut self) {
        self.lease = LeaseWindow::Lost;
    }

    /// The current lease window.
    pub fn lease(&self) -> LeaseWindow {
        self.lease
    }
    /// The layout.
    pub fn layout(&self) -> Layout {
        self.layout
    }
    /// The datacenter number.
    pub fn datacenter(&self) -> u64 {
        self.datacenter
    }
    /// The worker number in use.
    pub fn worker(&self) -> u64 {
        self.worker
    }
    /// What the node has done so far.
    pub fn stats(&self) -> &NodeStats {
        &self.stats
    }
    /// The epoch in Unix ms.
    pub fn epoch_ms(&self) -> u64 {
        self.epoch_ms
    }
    /// The first Unix ms this node has not put in an ID with its leased
    /// worker number (that number's last timestamp + 1; IDs made on a spare
    /// do not count), for a clean lease release; `None` before any ID.
    pub fn issued_below_ms(&self) -> Option<u64> {
        let last = self.parked.map_or(self.last_ms, |(_, last)| last);
        last.map(|l| l + self.epoch_ms + 1)
    }

    fn wall(&self) -> Result<u64, NodeError> {
        let now = self.clock.now_ms();
        now.checked_sub(self.epoch_ms).ok_or(NodeError::BeforeEpoch)
    }

    fn refuse(&mut self, e: NodeError) -> Result<u64, NodeError> {
        self.stats.refused += 1;
        if matches!(e, NodeError::LeaseExpired { .. } | NodeError::NoLease) {
            self.stats.lease_refusals += 1;
        }
        Err(e)
    }

    /// Sleep 1 ms and read the clock again.
    fn sleep_once(&self) -> Result<u64, NodeError> {
        self.clock.sleep_ms(1);
        self.wall()
    }

    /// The next ID, or why not. State only changes when an ID is issued.
    pub fn next_id(&mut self) -> Result<u64, NodeError> {
        if self.lease == LeaseWindow::Lost {
            return self.refuse(NodeError::NoLease);
        }
        let mut wall = match self.wall() {
            Ok(w) => w,
            Err(e) => return self.refuse(e),
        };
        // The lease's start is a floor: wait for it (briefly) if this
        // node's clock is a little behind the store's.
        if let LeaseWindow::Held { valid_from_ms, .. } = self.lease {
            let from = valid_from_ms.saturating_sub(self.epoch_ms);
            if wall < from {
                if from - wall > MAX_VALID_FROM_WAIT_MS {
                    let now_ms = wall + self.epoch_ms;
                    return self.refuse(NodeError::NotYetValid {
                        now_ms,
                        valid_from_ms,
                    });
                }
                // Bounded even if the clock steps back during the wait.
                for _ in 0..MAX_VALID_FROM_WAIT_MS {
                    if wall >= from {
                        break;
                    }
                    wall = match self.sleep_once() {
                        Ok(w) => w,
                        Err(e) => return self.refuse(e),
                    };
                }
                if wall < from {
                    let now_ms = wall + self.epoch_ms;
                    return self.refuse(NodeError::NotYetValid {
                        now_ms,
                        valid_from_ms,
                    });
                }
            }
        }

        let mut now;
        let mut borrowing;
        let mut worker;
        let mut exhausted = false;
        let sequence = loop {
            // 1. Clock rollback.
            now = wall;
            borrowing = false;
            worker = self.worker;
            let mut last = self.last_ms;
            if let Some(l) = last {
                if now < l {
                    if !self.in_rollback {
                        self.in_rollback = true;
                        self.stats.rollback_events += 1;
                    }
                    let backwards = |now: u64| NodeError::ClockMovedBackwards {
                        last_ms: l + self.epoch_ms,
                        now_ms: now + self.epoch_ms,
                    };
                    match self.strategy {
                        Rollback::Refuse => return self.refuse(backwards(now)),
                        Rollback::Wait { max_ms } => {
                            if l - now > max_ms {
                                return self.refuse(backwards(now));
                            }
                            let mut slept = 0;
                            while now < l {
                                // The clock stepped back again meanwhile.
                                if slept >= max_ms {
                                    return self.refuse(backwards(now));
                                }
                                slept += 1;
                                self.stats.rollback_wait_ms += 1;
                                now = match self.sleep_once() {
                                    Ok(t) => t,
                                    Err(e) => return self.refuse(e),
                                };
                            }
                            wall = now;
                        }
                        Rollback::Borrow { .. } => {
                            now = l; // logical time: stay on the last millisecond
                            borrowing = true;
                        }
                        Rollback::SpareWorker => match self.spares.last() {
                            Some(&w) => {
                                worker = w;
                                last = None; // a spare has no history
                            }
                            None => return self.refuse(backwards(now)),
                        },
                    }
                } else {
                    self.in_rollback = false;
                }
            }

            // 2. Sequence inside the millisecond.
            let Some(l) = last.filter(|&l| l == now) else {
                break 0;
            };
            let next = (self.sequence + 1) & self.layout.max_sequence();
            if next > 0 {
                break next;
            }
            exhausted = true;
            if borrowing {
                now = l + 1; // borrow the next millisecond
                break 0;
            }
            while now == l {
                self.stats.exhaustion_wait_ms += 1;
                now = match self.sleep_once() {
                    Ok(t) => t,
                    Err(e) => return self.refuse(e),
                };
            }
            wall = now;
            if now > l {
                break 0;
            }
            // The clock stepped back during the wait. Sleeping on could take
            // hours, so this is a rollback like any other: back to step 1.
        };
        if borrowing {
            let ahead = now - wall;
            if let Rollback::Borrow { max_ahead_ms } = self.strategy {
                if ahead > max_ahead_ms {
                    let e = NodeError::ClockMovedBackwards {
                        last_ms: now + self.epoch_ms,
                        now_ms: wall + self.epoch_ms,
                    };
                    return self.refuse(e);
                }
            }
            self.stats.max_ahead_ms = self.stats.max_ahead_ms.max(ahead);
        }

        // 3. Limits and the lease fence, checked on the timestamp the ID
        //    will carry (so a pause between this check and the caller using
        //    the ID cannot matter).
        if now > self.layout.max_timestamp() {
            return self.refuse(NodeError::TimestampOverflow);
        }
        if let LeaseWindow::Held { expires_ms, .. } = self.lease {
            let ts_ms = now + self.epoch_ms;
            if ts_ms >= expires_ms {
                return self.refuse(NodeError::LeaseExpired { ts_ms, expires_ms });
            }
        }

        // 4. Commit.
        if worker != self.worker {
            self.spares.pop();
            self.parked.get_or_insert((self.worker, self.last_ms));
            self.worker = worker;
            self.stats.spare_switches += 1;
        }
        if borrowing {
            self.stats.borrowed_ids += 1;
        }
        if exhausted {
            self.stats.exhaustion_waits += 1;
        }
        self.last_ms = Some(now);
        self.sequence = sequence;
        self.stats.issued += 1;
        Ok(self.layout.compose(&SnowflakeParts {
            timestamp_ms: now,
            datacenter: self.datacenter,
            worker: self.worker,
            sequence,
        }))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::clock::FakeClock;
    use crate::snowflake::{Snowflake, TUTORIAL_EPOCH_MS};
    use std::collections::HashSet;

    const T: u64 = TUTORIAL_EPOCH_MS + 10_000;

    fn node(clock: &Arc<FakeClock>, layout: Layout, strategy: Rollback) -> IdNode {
        IdNode::new(clock.clone(), TUTORIAL_EPOCH_MS, layout, 1, 7, strategy).unwrap()
    }

    #[test]
    fn layouts_use_63_bits_and_round_trip() {
        for l in [Layout::SNOWFLAKE, Layout::WIDE_FLEET] {
            assert!(Layout::new(
                l.timestamp_bits,
                l.datacenter_bits,
                l.worker_bits,
                l.sequence_bits
            )
            .is_ok());
            let p = SnowflakeParts {
                timestamp_ms: 123_456,
                datacenter: 3,
                worker: l.max_worker(),
                sequence: l.max_sequence(),
            };
            assert_eq!(l.decompose(l.compose(&p)), p);
        }
        assert_eq!(Layout::SNOWFLAKE.ids_per_ms(), 4_096);
        assert_eq!(Layout::WIDE_FLEET.ids_per_ms(), 256);
        assert_eq!(Layout::WIDE_FLEET.max_worker(), 511);
        assert!((Layout::SNOWFLAKE.lifetime_years() - 69.7).abs() < 0.1);
        assert!(Layout::new(41, 5, 5, 11).is_err());
        assert!(Layout::new(41, 5, 17, 0).is_err());
        let e = Layout::new(30, 5, 5, 23).unwrap_err();
        assert!(e.to_string().contains("63 bits"));
    }

    /// With the Snowflake layout, refuse-on-rollback and no lease, the node
    /// is the textbook generator: same IDs, same waits, same refusals.
    #[test]
    fn same_ids_as_the_textbook_snowflake() {
        let c1 = Arc::new(FakeClock::new(T));
        let c2 = Arc::new(FakeClock::new(T));
        let mut a = Snowflake::new(c1.clone(), TUTORIAL_EPOCH_MS, 1, 7).unwrap();
        let mut b = node(&c2, Layout::SNOWFLAKE, Rollback::Refuse);
        for step in 0..9_000u64 {
            if step == 5_000 {
                c1.rewind(3);
                c2.rewind(3);
            }
            if step == 5_010 {
                c1.advance(4);
                c2.advance(4);
            }
            match (a.next_id(), b.next_id()) {
                (Ok(x), Ok(y)) => assert_eq!(x, y, "step {step}"),
                (Err(_), Err(_)) => {}
                other => panic!("step {step}: {other:?}"),
            }
        }
        assert_eq!(a.waited_ms(), b.stats().exhaustion_wait_ms);
        assert_eq!(b.stats().rollback_events, 1);
        assert_eq!(b.stats().refused, 10);
    }

    #[test]
    fn narrow_sequence_caps_per_node_throughput() {
        let clock = Arc::new(FakeClock::new(T));
        let mut n = node(&clock, Layout::WIDE_FLEET, Rollback::Refuse);
        for _ in 0..1_000 {
            n.next_id().unwrap();
        }
        // 1,000 IDs at 256 per ms: the clock had to move 3 ms.
        assert_eq!(n.stats().exhaustion_waits, 3);
        assert_eq!(clock.now_ms() - T, 3);
    }

    /// A 5 ms step back, handled by each strategy.
    fn step_back(
        strategy: Rollback,
        spares: Vec<u64>,
    ) -> (Vec<Result<u64, NodeError>>, IdNode, Arc<FakeClock>) {
        let clock = Arc::new(FakeClock::new(T));
        let mut n = node(&clock, Layout::WIDE_FLEET, strategy)
            .with_spares(spares)
            .unwrap();
        let mut out = vec![n.next_id()];
        clock.rewind(5);
        for _ in 0..3 {
            out.push(n.next_id());
        }
        (out, n, clock)
    }

    #[test]
    fn rollback_refuse_is_down_for_the_whole_step() {
        let (out, n, _) = step_back(Rollback::Refuse, vec![]);
        assert!(out[1..]
            .iter()
            .all(|r| matches!(r, Err(NodeError::ClockMovedBackwards { .. }))));
        assert_eq!((n.stats().rollback_events, n.stats().refused), (1, 3));
    }

    #[test]
    fn rollback_wait_sleeps_through_short_steps_and_refuses_long_ones() {
        let (out, n, clock) = step_back(Rollback::Wait { max_ms: 10 }, vec![]);
        assert!(out.iter().all(|r| r.is_ok()));
        assert_eq!(n.stats().rollback_wait_ms, 5);
        assert_eq!(clock.slept_ms(), 5);
        let ids: Vec<u64> = out.into_iter().map(Result::unwrap).collect();
        assert!(ids.windows(2).all(|w| w[0] < w[1]), "still increasing");
        let (out, _, _) = step_back(Rollback::Wait { max_ms: 4 }, vec![]);
        assert!(out[1].is_err(), "a 5 ms step is longer than 4 ms");
    }

    #[test]
    fn rollback_borrow_keeps_counting_on_the_last_millisecond() {
        let clock = Arc::new(FakeClock::new(T));
        let mut n = node(
            &clock,
            Layout::WIDE_FLEET,
            Rollback::Borrow { max_ahead_ms: 3 },
        );
        let first = n.next_id().unwrap();
        clock.rewind(2);
        let mut ids = vec![first];
        // 255 more fit in the last millisecond; then it borrows ms +1 (3 ahead).
        for _ in 0..(255 + 256) {
            ids.push(n.next_id().unwrap());
        }
        assert!(ids.windows(2).all(|w| w[0] < w[1]));
        assert_eq!(clock.slept_ms(), 0, "borrowing never waits");
        let l = Layout::WIDE_FLEET;
        assert_eq!(l.decompose(*ids.last().unwrap()).timestamp_ms, 10_001);
        assert_eq!(n.stats().max_ahead_ms, 3);
        assert_eq!(n.stats().borrowed_ids, 511);
        // Borrowing a 4th millisecond ahead is refused.
        assert!(matches!(
            n.next_id(),
            Err(NodeError::ClockMovedBackwards { .. })
        ));
        assert_eq!(n.stats().rollback_events, 1, "one step, counted once");
    }

    #[test]
    fn rollback_spare_worker_switches_history() {
        let (out, n, clock) = step_back(Rollback::SpareWorker, vec![300]);
        assert!(out.iter().all(|r| r.is_ok()));
        assert_eq!((n.worker(), n.stats().spare_switches), (300, 1));
        assert_eq!(clock.slept_ms(), 0);
        let l = Layout::WIDE_FLEET;
        let ids: HashSet<u64> = out.into_iter().map(Result::unwrap).collect();
        assert_eq!(ids.len(), 4);
        let workers: HashSet<u64> = ids.iter().map(|&i| l.decompose(i).worker).collect();
        assert_eq!(workers, [7, 300].into_iter().collect());
        // A second step with no spares left is refused.
        let mut n = n;
        clock.rewind(10);
        assert!(n.next_id().is_err());
        assert!(
            IdNode::new(clock.clone(), 0, l, 0, 0, Rollback::SpareWorker)
                .unwrap()
                .with_spares(vec![512])
                .is_err()
        );
    }

    #[test]
    fn lease_fence_refuses_timestamps_at_or_after_expiry() {
        let clock = Arc::new(FakeClock::new(T));
        let mut n = node(&clock, Layout::WIDE_FLEET, Rollback::Refuse);
        n.assign(9, T - 100, T + 2).unwrap();
        assert!(n.next_id().is_ok());
        clock.advance(1);
        assert!(n.next_id().is_ok());
        clock.advance(1);
        assert_eq!(
            n.next_id(),
            Err(NodeError::LeaseExpired {
                ts_ms: T + 2,
                expires_ms: T + 2
            })
        );
        n.lose_lease();
        assert_eq!(n.next_id(), Err(NodeError::NoLease));
        assert_eq!(n.stats().lease_refusals, 2);
        // A new lease starting 3 ms in the future: the node waits for it.
        n.assign(9, T + 5, T + 1_000).unwrap();
        let p = Layout::WIDE_FLEET.decompose(n.next_id().unwrap());
        assert_eq!(p.timestamp_ms + TUTORIAL_EPOCH_MS, T + 5);
        n.assign(9, T + 5_000, T + 9_000).unwrap();
        assert!(matches!(n.next_id(), Err(NodeError::NotYetValid { .. })));
        assert!(n.assign(600, 0, 1).is_err());
        assert!(format!("{n:?}").contains("IdNode"));
    }

    #[test]
    fn errors_display() {
        let l = Layout::SNOWFLAKE;
        for e in [
            NodeError::InvalidLayout(l),
            NodeError::InvalidNode {
                datacenter: 1,
                worker: 2,
            },
            NodeError::ClockMovedBackwards {
                last_ms: 5,
                now_ms: 3,
            },
            NodeError::BeforeEpoch,
            NodeError::TimestampOverflow,
            NodeError::NoLease,
            NodeError::LeaseExpired {
                ts_ms: 1,
                expires_ms: 1,
            },
            NodeError::NotYetValid {
                now_ms: 1,
                valid_from_ms: 2,
            },
        ] {
            assert!(!e.to_string().is_empty());
        }
        for s in [
            Rollback::Refuse,
            Rollback::Wait { max_ms: 1 },
            Rollback::Borrow { max_ahead_ms: 1 },
            Rollback::SpareWorker,
        ] {
            assert!(!s.name().is_empty());
        }
        let clock = Arc::new(FakeClock::new(TUTORIAL_EPOCH_MS - 1));
        let mut n = node(&clock, l, Rollback::Refuse);
        assert_eq!(n.next_id(), Err(NodeError::BeforeEpoch));
        clock.set(TUTORIAL_EPOCH_MS + l.max_timestamp() + 1);
        assert_eq!(n.next_id(), Err(NodeError::TimestampOverflow));
        assert!(IdNode::new(clock.clone(), 0, l, 32, 0, Rollback::Refuse).is_err());
        assert_eq!(
            (n.datacenter(), n.epoch_ms(), n.layout(), n.lease()),
            (1, TUTORIAL_EPOCH_MS, l, LeaseWindow::Static)
        );
    }
}
