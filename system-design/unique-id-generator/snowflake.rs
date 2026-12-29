//! Snowflake IDs: 64-bit, roughly time-ordered, no coordination at runtime.
//!
//! Twitter announced Snowflake in 2010 to replace a MySQL auto-increment
//! column. Each ID packs three things into one positive 64-bit integer:
//!
//! ```text
//!  63  62                                     22 21      17 16      12 11          0
//! +---+-----------------------------------------+----------+----------+-------------+
//! | 0 | timestamp: ms since a custom epoch (41) | dc (5)   | worker(5)| sequence(12)|
//! +---+-----------------------------------------+----------+----------+-------------+
//! ```
//!
//! * 41 bits of milliseconds last 2^41 ms = about 69.7 years after the
//!   epoch. A *custom* epoch (here 2026-01-01) starts that clock at the
//!   system's launch instead of wasting decades since 1970.
//! * 5 + 5 bits name the machine: 32 datacenters x 32 workers. Two machines
//!   with the same pair would produce duplicates, so assigning them is the
//!   one piece of coordination left (a config file, ZooKeeper, etcd).
//! * 12 bits count IDs inside one millisecond: 4,096 per ms per worker,
//!   about 4 million per second. When they run out the generator waits for
//!   the next millisecond.
//!
//! Sorting the IDs sorts them by creation time (to the millisecond, and
//! exactly within one worker), so they make good primary keys for B-trees
//! and let a timeline be paged with "IDs below X".
//!
//! The clock is the weak point: if it moves backwards (an NTP correction, a
//! VM restored from a snapshot) the generator could issue an ID it has
//! already issued. This one refuses with [`SnowflakeError::ClockMovedBackwards`]
//! until the clock has caught up again.
//!
//! Author: Animesh Kumar Dubey

use crate::clock::Clock;
use std::fmt;
use std::sync::Arc;

/// Bits for the millisecond timestamp.
pub const TIMESTAMP_BITS: u32 = 41;
/// Bits for the datacenter number.
pub const DATACENTER_BITS: u32 = 5;
/// Bits for the worker number inside a datacenter.
pub const WORKER_BITS: u32 = 5;
/// Bits for the per-millisecond sequence.
pub const SEQUENCE_BITS: u32 = 12;

/// Largest datacenter number (31).
pub const MAX_DATACENTER: u64 = (1 << DATACENTER_BITS) - 1;
/// Largest worker number (31).
pub const MAX_WORKER: u64 = (1 << WORKER_BITS) - 1;
/// Largest sequence number (4095).
pub const MAX_SEQUENCE: u64 = (1 << SEQUENCE_BITS) - 1;
/// Largest timestamp (2^41 - 1 ms after the epoch).
pub const MAX_TIMESTAMP: u64 = (1 << TIMESTAMP_BITS) - 1;

const WORKER_SHIFT: u32 = SEQUENCE_BITS;
const DATACENTER_SHIFT: u32 = SEQUENCE_BITS + WORKER_BITS;
const TIMESTAMP_SHIFT: u32 = SEQUENCE_BITS + WORKER_BITS + DATACENTER_BITS;

/// The epoch Twitter's Snowflake used: 2010-11-04T01:42:54.657Z.
pub const TWITTER_EPOCH_MS: u64 = 1_288_834_974_657;
/// The epoch used in this lesson: 2026-01-01T00:00:00Z.
pub const TUTORIAL_EPOCH_MS: u64 = 1_767_225_600_000;

/// Why a Snowflake generator refused to produce an ID.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum SnowflakeError {
    /// The datacenter or worker number does not fit in 5 bits.
    InvalidNode {
        /// The datacenter number given.
        datacenter: u64,
        /// The worker number given.
        worker: u64,
    },
    /// The clock reads earlier than the last ID's millisecond. Issuing an ID
    /// now could repeat one, so the generator refuses until it catches up.
    ClockMovedBackwards {
        /// Unix ms of the last ID issued.
        last_ms: u64,
        /// Unix ms the clock reads now.
        now_ms: u64,
    },
    /// The clock reads before the custom epoch.
    BeforeEpoch {
        /// Unix ms the clock reads.
        now_ms: u64,
        /// The generator's epoch in Unix ms.
        epoch_ms: u64,
    },
    /// More than 2^41 ms (about 69.7 years) have passed since the epoch.
    TimestampOverflow,
}

impl fmt::Display for SnowflakeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            SnowflakeError::InvalidNode { datacenter, worker } => write!(
                f,
                "datacenter {datacenter} / worker {worker} out of range (0..={MAX_DATACENTER} / 0..={MAX_WORKER})"
            ),
            SnowflakeError::ClockMovedBackwards { last_ms, now_ms } => write!(
                f,
                "clock moved backwards by {} ms (last id at {last_ms}, now {now_ms}); refusing to generate",
                last_ms - now_ms
            ),
            SnowflakeError::BeforeEpoch { now_ms, epoch_ms } => {
                write!(f, "clock {now_ms} is before the epoch {epoch_ms}")
            }
            SnowflakeError::TimestampOverflow => write!(f, "41-bit timestamp exhausted"),
        }
    }
}

impl std::error::Error for SnowflakeError {}

/// The fields of a Snowflake ID.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SnowflakeParts {
    /// Milliseconds since the generator's epoch.
    pub timestamp_ms: u64,
    /// Datacenter number (0..=31).
    pub datacenter: u64,
    /// Worker number (0..=31).
    pub worker: u64,
    /// Sequence inside the millisecond (0..=4095).
    pub sequence: u64,
}

impl SnowflakeParts {
    /// Packs the fields into an ID. Fields that are too wide are masked,
    /// which is why [`Snowflake::new`] validates the node numbers first.
    pub fn compose(&self) -> u64 {
        (self.timestamp_ms & MAX_TIMESTAMP) << TIMESTAMP_SHIFT
            | (self.datacenter & MAX_DATACENTER) << DATACENTER_SHIFT
            | (self.worker & MAX_WORKER) << WORKER_SHIFT
            | (self.sequence & MAX_SEQUENCE)
    }
}

/// Splits an ID into its fields. Pure bit arithmetic: any service can read
/// the creation time of an ID without asking anyone.
pub fn decompose(id: u64) -> SnowflakeParts {
    SnowflakeParts {
        timestamp_ms: (id >> TIMESTAMP_SHIFT) & MAX_TIMESTAMP,
        datacenter: (id >> DATACENTER_SHIFT) & MAX_DATACENTER,
        worker: (id >> WORKER_SHIFT) & MAX_WORKER,
        sequence: id & MAX_SEQUENCE,
    }
}

/// A Snowflake generator for one (datacenter, worker) pair.
///
/// One generator must hand out IDs one at a time, so `next_id` takes `&mut
/// self`: to share it between threads, put it behind a `Mutex` (as
/// [`crate::server`] does). Running two generators with the same node
/// numbers would produce duplicates.
pub struct Snowflake {
    clock: Arc<dyn Clock>,
    epoch_ms: u64,
    datacenter: u64,
    worker: u64,
    last_ms: Option<u64>, // ms since epoch of the last ID
    sequence: u64,
    waited_ms: u64,
}

impl fmt::Debug for Snowflake {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("Snowflake")
            .field("epoch_ms", &self.epoch_ms)
            .field("datacenter", &self.datacenter)
            .field("worker", &self.worker)
            .field("last_ms", &self.last_ms)
            .field("sequence", &self.sequence)
            .finish()
    }
}

impl Snowflake {
    /// A generator for `datacenter` and `worker` (each 0..=31) counting
    /// milliseconds from `epoch_ms` (Unix ms).
    pub fn new(
        clock: Arc<dyn Clock>,
        epoch_ms: u64,
        datacenter: u64,
        worker: u64,
    ) -> Result<Self, SnowflakeError> {
        if datacenter > MAX_DATACENTER || worker > MAX_WORKER {
            return Err(SnowflakeError::InvalidNode { datacenter, worker });
        }
        Ok(Snowflake {
            clock,
            epoch_ms,
            datacenter,
            worker,
            last_ms: None,
            sequence: 0,
            waited_ms: 0,
        })
    }

    /// The generator's epoch in Unix ms.
    pub fn epoch_ms(&self) -> u64 {
        self.epoch_ms
    }

    /// Total milliseconds spent waiting because a millisecond's 4,096
    /// sequence numbers were used up.
    pub fn waited_ms(&self) -> u64 {
        self.waited_ms
    }

    fn since_epoch(&self) -> Result<u64, SnowflakeError> {
        let now = self.clock.now_ms();
        if now < self.epoch_ms {
            return Err(SnowflakeError::BeforeEpoch {
                now_ms: now,
                epoch_ms: self.epoch_ms,
            });
        }
        Ok(now - self.epoch_ms)
    }

    /// The next ID.
    ///
    /// * Same millisecond as the last ID: the sequence goes up by one. After
    ///   4,095 it wraps to 0 and the generator waits for the clock to reach
    ///   the next millisecond (sleeping 1 ms at a time on the injected clock).
    /// * A later millisecond: the sequence restarts at 0.
    /// * An earlier millisecond, also one that shows up during that wait:
    ///   [`SnowflakeError::ClockMovedBackwards`]; no state changes, so the
    ///   generator works again once the clock passes the last ID's
    ///   millisecond.
    pub fn next_id(&mut self) -> Result<u64, SnowflakeError> {
        let mut now = self.since_epoch()?;
        let mut sequence = 0;
        if let Some(last) = self.last_ms {
            if now == last {
                sequence = (self.sequence + 1) & MAX_SEQUENCE;
                if sequence == 0 {
                    // 4,096 IDs in this millisecond already: wait it out.
                    // Only while the clock reads this very millisecond: if
                    // it steps back now, sleeping until it is past `last`
                    // again could take hours.
                    while now == last {
                        self.clock.sleep_ms(1);
                        self.waited_ms += 1;
                        now = self.since_epoch()?;
                    }
                }
            }
            if now < last {
                return Err(SnowflakeError::ClockMovedBackwards {
                    last_ms: last + self.epoch_ms,
                    now_ms: now + self.epoch_ms,
                });
            }
        }
        if now > MAX_TIMESTAMP {
            return Err(SnowflakeError::TimestampOverflow);
        }
        self.last_ms = Some(now);
        self.sequence = sequence;
        Ok(SnowflakeParts {
            timestamp_ms: now,
            datacenter: self.datacenter,
            worker: self.worker,
            sequence,
        }
        .compose())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::clock::FakeClock;

    const T: u64 = TUTORIAL_EPOCH_MS + 1_000;

    fn gen(clock: &Arc<FakeClock>, dc: u64, w: u64) -> Snowflake {
        Snowflake::new(clock.clone(), TUTORIAL_EPOCH_MS, dc, w).unwrap()
    }

    #[test]
    fn layout_uses_63_bits() {
        assert_eq!(
            TIMESTAMP_BITS + DATACENTER_BITS + WORKER_BITS + SEQUENCE_BITS,
            63
        );
        let max = SnowflakeParts {
            timestamp_ms: MAX_TIMESTAMP,
            datacenter: 31,
            worker: 31,
            sequence: 4095,
        }
        .compose();
        assert_eq!(
            max,
            i64::MAX as u64,
            "the sign bit stays 0, so IDs fit a signed BIGINT"
        );
    }

    #[test]
    fn compose_and_decompose_round_trip() {
        let p = SnowflakeParts {
            timestamp_ms: 123_456_789,
            datacenter: 3,
            worker: 17,
            sequence: 4000,
        };
        assert_eq!(decompose(p.compose()), p);
        assert_eq!(p.compose() >> 22, 123_456_789);
    }

    #[test]
    fn sequence_counts_within_a_millisecond_and_resets() {
        let clock = Arc::new(FakeClock::new(T));
        let mut g = gen(&clock, 1, 2);
        let a = decompose(g.next_id().unwrap());
        let b = decompose(g.next_id().unwrap());
        clock.advance(1);
        let c = decompose(g.next_id().unwrap());
        assert_eq!((a.sequence, b.sequence, c.sequence), (0, 1, 0));
        assert_eq!((a.timestamp_ms, c.timestamp_ms), (1_000, 1_001));
        assert_eq!((a.datacenter, a.worker), (1, 2));
    }

    #[test]
    fn ids_increase() {
        let clock = Arc::new(FakeClock::new(T));
        let mut g = gen(&clock, 0, 0);
        let mut last = 0;
        for i in 0..10_000u64 {
            if i % 1_000 == 0 {
                clock.advance(1);
            }
            let id = g.next_id().unwrap();
            assert!(id > last);
            last = id;
        }
    }

    #[test]
    fn overflow_waits_for_the_next_millisecond() {
        let clock = Arc::new(FakeClock::new(T));
        let mut g = gen(&clock, 0, 0);
        for _ in 0..=MAX_SEQUENCE {
            g.next_id().unwrap();
        }
        assert_eq!(clock.slept_ms(), 0);
        let p = decompose(g.next_id().unwrap());
        assert_eq!((p.timestamp_ms, p.sequence), (1_001, 0));
        assert_eq!((g.waited_ms(), clock.slept_ms()), (1, 1));
    }

    #[test]
    fn clock_moving_backwards_is_refused_until_it_catches_up() {
        let clock = Arc::new(FakeClock::new(T));
        let mut g = gen(&clock, 0, 0);
        let first = g.next_id().unwrap();
        clock.rewind(5);
        let err = g.next_id().unwrap_err();
        assert_eq!(
            err,
            SnowflakeError::ClockMovedBackwards {
                last_ms: T,
                now_ms: T - 5
            }
        );
        assert!(err.to_string().contains("5 ms"));
        clock.advance(5); // same millisecond as `first`: allowed, sequence 1
        let again = g.next_id().unwrap();
        assert!(again > first);
        assert_eq!(decompose(again).sequence, 1);
    }

    #[test]
    fn different_workers_never_collide_in_the_same_millisecond() {
        let clock = Arc::new(FakeClock::new(T));
        let (mut a, mut b) = (gen(&clock, 0, 1), gen(&clock, 0, 2));
        let ids: std::collections::HashSet<u64> = (0..100)
            .flat_map(|_| [a.next_id().unwrap(), b.next_id().unwrap()])
            .collect();
        assert_eq!(ids.len(), 200);
    }

    #[test]
    fn invalid_nodes_and_bad_clocks() {
        let clock = Arc::new(FakeClock::new(T));
        assert_eq!(
            Snowflake::new(clock.clone(), TUTORIAL_EPOCH_MS, 32, 0).unwrap_err(),
            SnowflakeError::InvalidNode {
                datacenter: 32,
                worker: 0
            }
        );
        assert!(Snowflake::new(clock.clone(), TUTORIAL_EPOCH_MS, 0, 32).is_err());
        let mut g = gen(&clock, 0, 0);
        clock.set(TUTORIAL_EPOCH_MS - 1);
        assert!(matches!(
            g.next_id(),
            Err(SnowflakeError::BeforeEpoch { .. })
        ));
        clock.set(TUTORIAL_EPOCH_MS + MAX_TIMESTAMP + 1);
        assert_eq!(g.next_id(), Err(SnowflakeError::TimestampOverflow));
        for e in [
            SnowflakeError::TimestampOverflow,
            SnowflakeError::BeforeEpoch {
                now_ms: 1,
                epoch_ms: 2,
            },
        ] {
            assert!(!e.to_string().is_empty());
        }
        assert!(format!("{g:?}").contains("Snowflake"));
        assert_eq!(g.epoch_ms(), TUTORIAL_EPOCH_MS);
    }

    #[test]
    fn twitter_epoch_matches_its_publicly_known_first_id_era() {
        // An ID made "now" with Twitter's epoch has a timestamp field of
        // (now - 2010-11-04) ms; for 2026-01-01 that is about 15.2 years.
        let years = (TUTORIAL_EPOCH_MS - TWITTER_EPOCH_MS) as f64 / 1000.0 / 86_400.0 / 365.25;
        assert!((15.1..15.2).contains(&years), "{years}");
    }
}
