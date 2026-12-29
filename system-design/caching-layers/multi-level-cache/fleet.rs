//! The read and write paths through all three levels, for a small fleet of
//! application instances that share one L2 cluster and one database.
//!
//! **Read** (`Fleet::read`) on instance `i`:
//!
//! 1. L1 of instance `i`: a hit (or a negative hit) answers in microseconds.
//! 2. On a miss, one fetch per key per instance ([`SingleFlight`]): other
//!    readers of the same key on the same instance wait for it. A fetch
//!    that started before a write this instance knows about is not joined.
//! 3. The fetch asks L2 (the key's owners on the ring); a hit fills L1.
//! 4. An L2 miss queries the database, then fills L2 (every owner) and L1.
//!    A missing row is cached as a negative entry in both.
//!
//! **Write** (`Fleet::write`) on instance `i`:
//!
//! 1. Commit to the database; the row's version goes up by one.
//! 2. Write the new value to L2 (versioned, so a concurrent older fill
//!    loses).
//! 3. Stop sharing instance `i`'s running fetch of the key, and put the value
//!    in its own L1, with a floor (read-your-writes for the writer).
//! 4. Publish `(key, version)` on the invalidation bus; every other instance
//!    stops sharing its running fetch and drops its L1 entry if it is older.
//!    Here delivery is immediate (or lost, by the bus's drop rules); the
//!    simulation adds the delay.
//!
//! An instance that dies between steps 1 and 2 leaves the old version in L2
//! with nobody told: see "Consistency choices" in the README.
//!
//! The HTTP service ([`crate::server`]) is one `Fleet<String>`; the worked
//! examples drive one on a virtual clock. Every lock is held only for one
//! level's operation (a write also forgets the running fetch under the lock of
//! the L1 it changes), never across a database call.
//!
//! Author: Animesh Kumar Dubey

use crate::bus::{Bus, BusConfig, Invalidation};
use crate::coalesce::SingleFlight;
use crate::db::Database;
use crate::l1::{L1Config, NearCache, PutOutcome};
use crate::l2::{L2Cluster, L2Config};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Condvar, Mutex, MutexGuard};
use std::time::Duration;

/// Bytes a value takes (for the memory estimates).
pub trait ValueSize {
    /// Size in bytes.
    fn size(&self) -> u32;
}

impl ValueSize for String {
    fn size(&self) -> u32 {
        self.len() as u32
    }
}

impl ValueSize for () {
    fn size(&self) -> u32 {
        0
    }
}

/// Where a read was answered.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Source {
    /// The instance's near cache.
    L1,
    /// The shared cache cluster.
    L2,
    /// The database.
    Db,
}

impl Source {
    /// Name used in responses and labels.
    pub fn as_str(self) -> &'static str {
        match self {
            Source::L1 => "l1",
            Source::L2 => "l2",
            Source::Db => "db",
        }
    }
}

/// The answer to a read.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReadResult<V> {
    /// Row version (0: the row does not exist).
    pub version: u64,
    /// The value (`None`: the row does not exist).
    pub value: Option<V>,
    /// Where it came from.
    pub source: Source,
    /// True if this read waited for another reader's fetch.
    pub coalesced: bool,
    /// L2 network requests this read made (0 for an L1 hit or a coalesced read).
    pub l2_requests: u32,
    /// Of those, requests that timed out on a dead node.
    pub l2_timeouts: u32,
}

/// Settings of a fleet.
#[derive(Debug, Clone)]
pub struct FleetConfig {
    /// Application instances (each with its own L1).
    pub instances: usize,
    /// L1 settings (`None`: no near cache, L2 only).
    pub l1: Option<L1Config>,
    /// L2 settings.
    pub l2: L2Config,
    /// Invalidation bus settings (only the drop rules and loss rate matter
    /// here: delivery is immediate).
    pub bus: BusConfig,
    /// Rows `1..=catalog` exist from the start.
    pub catalog: u64,
    /// One fetch per key per instance at a time.
    pub coalesce: bool,
    /// Publish invalidations on writes.
    pub invalidate: bool,
    /// The writer puts its own write into its L1.
    pub local_write_through: bool,
}

impl Default for FleetConfig {
    fn default() -> Self {
        FleetConfig {
            instances: 4,
            l1: Some(L1Config {
                capacity: 1_000,
                ..L1Config::default()
            }),
            l2: L2Config {
                nodes: 3,
                capacity_per_node: 10_000,
                replicas: 2,
                ..L2Config::default()
            },
            bus: BusConfig {
                loss: 0.0,
                ..BusConfig::default()
            },
            catalog: 1_000_000,
            coalesce: true,
            invalidate: true,
            local_write_through: true,
        }
    }
}

/// Fleet-wide counters (the per-level ones live in the caches).
#[derive(Debug, Default)]
pub struct FleetStats {
    /// Reads answered by L1.
    pub from_l1: AtomicU64,
    /// Reads answered by L2.
    pub from_l2: AtomicU64,
    /// Reads answered by the database.
    pub from_db: AtomicU64,
    /// Reads that waited for another reader's fetch.
    pub coalesced: AtomicU64,
    /// L2 lookups that found a value.
    pub l2_hits: AtomicU64,
    /// L2 lookups that found a negative entry.
    pub l2_negative_hits: AtomicU64,
    /// L2 lookups that found nothing.
    pub l2_misses: AtomicU64,
    /// L2 fills refused as older than what the node held.
    pub l2_rejected_older: AtomicU64,
    /// Writes.
    pub writes: AtomicU64,
}

/// Longest wait of one query on a held database: every waiting reader keeps
/// its connection to the service, and a forgotten hold must not keep them all.
pub const MAX_HOLD: Duration = Duration::from_secs(60);

#[derive(Debug, Default)]
struct DbGate {
    held: Mutex<bool>,
    cv: Condvar,
    latency_ms: AtomicU64,
    waiting: AtomicU64,
}

/// Instances, their near caches, the L2 cluster, the database and the bus.
pub struct Fleet<V> {
    cfg: FleetConfig,
    l1s: Vec<Mutex<NearCache<V>>>,
    l2: Mutex<L2Cluster<V>>,
    db: Mutex<Database<V>>,
    bus: Mutex<Bus>,
    flights: Vec<SingleFlight<ReadResult<V>>>,
    gate: DbGate,
    stats: FleetStats,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|p| p.into_inner())
}

impl<V: Clone + ValueSize + Send + 'static> Fleet<V> {
    /// A fleet whose rows `1..=catalog` have value `seed(id)`.
    pub fn new(cfg: FleetConfig, seed: impl Fn(u64) -> V + Send + Sync + 'static) -> Self {
        let l1s = (0..cfg.instances)
            .map(|i| {
                let mut c = cfg.l1.clone().unwrap_or_default();
                c.seed = c.seed.wrapping_add(i as u64 * 7919);
                Mutex::new(NearCache::new(c))
            })
            .collect();
        Fleet {
            l1s,
            l2: Mutex::new(L2Cluster::new(cfg.l2.clone())),
            db: Mutex::new(Database::new(cfg.catalog, seed)),
            bus: Mutex::new(Bus::new(cfg.bus.clone(), cfg.instances)),
            flights: (0..cfg.instances).map(|_| SingleFlight::new()).collect(),
            gate: DbGate::default(),
            stats: FleetStats::default(),
            cfg,
        }
    }

    /// The settings.
    pub fn config(&self) -> &FleetConfig {
        &self.cfg
    }

    /// Fleet-wide counters.
    pub fn stats(&self) -> &FleetStats {
        &self.stats
    }

    /// Instances.
    pub fn instances(&self) -> usize {
        self.cfg.instances
    }

    /// Lock instance `i`'s near cache.
    pub fn l1(&self, i: usize) -> MutexGuard<'_, NearCache<V>> {
        lock(&self.l1s[i])
    }

    /// Lock the L2 cluster.
    pub fn l2(&self) -> MutexGuard<'_, L2Cluster<V>> {
        lock(&self.l2)
    }

    /// Lock the database.
    pub fn db(&self) -> MutexGuard<'_, Database<V>> {
        lock(&self.db)
    }

    /// Lock the bus (to add drop rules).
    pub fn bus(&self) -> MutexGuard<'_, Bus> {
        lock(&self.bus)
    }

    /// The coalescer of instance `i`.
    pub fn flights(&self, i: usize) -> &SingleFlight<ReadResult<V>> {
        &self.flights[i]
    }

    /// Make database queries wait until [`Fleet::release_db`], but none
    /// longer than [`MAX_HOLD`] (for demos and tests of coalescing).
    pub fn hold_db(&self) {
        *lock(&self.gate.held) = true;
    }

    /// Let held database queries go.
    pub fn release_db(&self) {
        *lock(&self.gate.held) = false;
        self.gate.cv.notify_all();
    }

    /// Add a real delay to every database query (HTTP service only).
    pub fn set_db_latency_ms(&self, ms: u64) {
        self.gate.latency_ms.store(ms, Ordering::Relaxed);
    }

    fn db_query(&self, key: u64) -> (u64, Option<V>) {
        {
            self.gate.waiting.fetch_add(1, Ordering::SeqCst);
            let g = lock(&self.gate.held);
            let _g = self
                .gate
                .cv
                .wait_timeout_while(g, MAX_HOLD, |held| *held)
                .unwrap_or_else(|p| p.into_inner());
            self.gate.waiting.fetch_sub(1, Ordering::SeqCst);
        }
        let ms = self.gate.latency_ms.load(Ordering::Relaxed);
        if ms > 0 {
            std::thread::sleep(Duration::from_millis(ms));
        }
        lock(&self.db).read(key)
    }

    fn fill_l1(&self, i: usize, key: u64, version: u64, value: &Option<V>, now_us: u64) {
        if self.cfg.l1.is_some() {
            let size = value.as_ref().map_or(0, |v| v.size());
            lock(&self.l1s[i]).put(key, version, value.clone(), size, now_us);
        }
    }

    fn fetch(&self, i: usize, key: u64, now_us: u64) -> ReadResult<V> {
        let r = lock(&self.l2).get(key, now_us);
        if let Some((version, value)) = r.found {
            let counter = if value.is_some() {
                &self.stats.l2_hits
            } else {
                &self.stats.l2_negative_hits
            };
            counter.fetch_add(1, Ordering::Relaxed);
            self.fill_l1(i, key, version, &value, now_us);
            return ReadResult {
                version,
                value,
                source: Source::L2,
                coalesced: false,
                l2_requests: r.requests,
                l2_timeouts: r.timeouts,
            };
        }
        self.stats.l2_misses.fetch_add(1, Ordering::Relaxed);
        let (version, value) = self.db_query(key);
        let size = value.as_ref().map_or(0, |v| v.size());
        let w = lock(&self.l2).set(key, version, value.clone(), size, now_us);
        self.stats
            .l2_rejected_older
            .fetch_add(w.rejected_older as u64, Ordering::Relaxed);
        self.fill_l1(i, key, version, &value, now_us);
        ReadResult {
            version,
            value,
            source: Source::Db,
            coalesced: false,
            l2_requests: r.requests + w.requests,
            l2_timeouts: r.timeouts,
        }
    }

    /// Read `key` on instance `i` at `now_us`.
    pub fn read(&self, i: usize, key: u64, now_us: u64) -> ReadResult<V> {
        if self.cfg.l1.is_some() {
            if let Some((version, value)) = lock(&self.l1s[i]).get(key, now_us) {
                self.stats.from_l1.fetch_add(1, Ordering::Relaxed);
                return ReadResult {
                    version,
                    value,
                    source: Source::L1,
                    coalesced: false,
                    l2_requests: 0,
                    l2_timeouts: 0,
                };
            }
        }
        let r = if self.cfg.coalesce {
            let (mut r, shared) = self.flights[i].run(key, || self.fetch(i, key, now_us));
            if shared {
                r.coalesced = true;
                r.l2_requests = 0;
                r.l2_timeouts = 0;
                self.stats.coalesced.fetch_add(1, Ordering::Relaxed);
            }
            r
        } else {
            self.fetch(i, key, now_us)
        };
        let counter = match r.source {
            Source::L1 => &self.stats.from_l1,
            Source::L2 => &self.stats.from_l2,
            Source::Db => &self.stats.from_db,
        };
        counter.fetch_add(1, Ordering::Relaxed);
        r
    }

    /// Write `key = value` from instance `i` at `now_us`. Returns the new
    /// version and the number of instances whose invalidation was lost.
    pub fn write(&self, i: usize, key: u64, value: V, now_us: u64) -> (u64, usize) {
        self.stats.writes.fetch_add(1, Ordering::Relaxed);
        let size = value.size();
        let version = lock(&self.db).write(key, value.clone(), now_us);
        let w = lock(&self.l2).set(key, version, Some(value.clone()), size, now_us);
        self.stats
            .l2_rejected_older
            .fetch_add(w.rejected_older as u64, Ordering::Relaxed);
        // A fetch that started before this write may carry the old version. No
        // reader that starts now may join it, and it must not fill L1 any
        // more. Both change under one hold of the L1 lock (here and on every
        // other instance below): a reader that sees the new version in L1 and
        // then misses must not find the old fetch, and a new fetch must not
        // fill L1 before the floor is there.
        {
            let mut l1 = lock(&self.l1s[i]);
            self.flights[i].forget(key);
            if self.cfg.l1.is_some() && self.cfg.local_write_through {
                l1.put_own_write(key, version, value, size, now_us);
            }
        }
        if self.cfg.l1.is_none() {
            return (version, 0);
        }
        let mut lost = 0;
        if self.cfg.invalidate {
            let msg = Invalidation {
                key,
                version,
                from: i,
            };
            let plan = lock(&self.bus).publish(msg, now_us);
            for (j, at) in plan {
                match at {
                    Some(_) => {
                        let mut l1 = lock(&self.l1s[j]);
                        self.flights[j].forget(key);
                        l1.invalidate(key, version, now_us);
                    }
                    None => lost += 1,
                }
            }
        }
        (version, lost)
    }

    /// Database queries started and not yet past the hold (see
    /// [`Fleet::hold_db`]).
    pub fn db_waiting(&self) -> u64 {
        self.gate.waiting.load(Ordering::SeqCst)
    }

    /// Sum of a counter over every instance's L1.
    pub fn l1_total(&self, f: impl Fn(&crate::l1::L1Stats) -> u64) -> u64 {
        self.l1s.iter().map(|l| f(lock(l).stats())).sum()
    }

    /// Put straight into instance `i`'s L1 (to stage a race in the examples).
    pub fn l1_put(
        &self,
        i: usize,
        key: u64,
        version: u64,
        value: Option<V>,
        now_us: u64,
    ) -> PutOutcome {
        let size = value.as_ref().map_or(0, |v| v.size());
        lock(&self.l1s[i]).put(key, version, value, size, now_us)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fleet() -> Fleet<String> {
        Fleet::new(
            FleetConfig {
                catalog: 100,
                ..FleetConfig::default()
            },
            |id| format!("item-{id} v1"),
        )
    }

    #[test]
    fn a_read_walks_down_the_levels_and_fills_them() {
        let f = fleet();
        let r = f.read(0, 42, 0);
        assert_eq!(
            (r.source, r.version, r.value.as_deref()),
            (Source::Db, 1, Some("item-42 v1"))
        );
        assert_eq!(
            r.l2_requests,
            2 + 2,
            "two owners missed, then filled on both"
        );
        assert_eq!(f.read(0, 42, 1).source, Source::L1);
        let r = f.read(1, 42, 2);
        assert_eq!((r.source, r.l2_requests), (Source::L2, 1));
        assert_eq!(f.db().reads(), 1);
        // A missing row is cached as a negative entry at both levels.
        let r = f.read(0, 500, 3);
        assert_eq!((r.source, r.value), (Source::Db, None));
        assert_eq!(f.read(0, 500, 4).source, Source::L1);
        assert_eq!(f.read(2, 500, 5).source, Source::L2);
        assert_eq!(f.db().reads(), 2);
    }

    #[test]
    fn a_write_reaches_every_instance() {
        let f = fleet();
        for i in 0..4 {
            f.read(i, 7, 0);
        }
        let (v, lost) = f.write(0, 7, "item-7 v2".into(), 10);
        assert_eq!((v, lost), (2, 0));
        for i in 0..4 {
            let r = f.read(i, 7, 20);
            assert_eq!(r.version, 2, "instance {i}");
        }
        assert_eq!(
            f.read(0, 7, 21).source,
            Source::L1,
            "writer's own L1 was updated"
        );
        assert_eq!(f.read(1, 7, 22).source, Source::L1);
    }

    #[test]
    fn a_lost_invalidation_leaves_one_instance_stale_until_its_ttl() {
        let f = fleet();
        for i in 0..4 {
            f.read(i, 7, 0);
        }
        f.bus().drop_next(2, 1);
        let (_, lost) = f.write(0, 7, "item-7 v2".into(), 10);
        assert_eq!(lost, 1);
        assert_eq!(f.read(2, 7, 20).version, 1, "stale");
        assert_eq!(f.read(1, 7, 20).version, 2);
        // After the L1 TTL (10 s +- 10%) instance 2 reads the new version.
        assert_eq!(f.read(2, 7, 11_000_001).version, 2);
    }

    #[test]
    fn l2_only_fleet_has_no_l1() {
        let f: Fleet<String> = Fleet::new(
            FleetConfig {
                l1: None,
                catalog: 10,
                ..FleetConfig::default()
            },
            |id| id.to_string(),
        );
        assert_eq!(f.read(0, 1, 0).source, Source::Db);
        assert_eq!(f.read(0, 1, 1).source, Source::L2);
        assert_eq!(f.write(0, 1, "x".into(), 2), (2, 0));
        assert_eq!(f.read(3, 1, 3).version, 2);
    }
}
