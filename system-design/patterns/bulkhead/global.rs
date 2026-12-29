//! Consistency choices for a limit shared by many instances.
//!
//! A dependency can take 40 concurrent calls; the fleet has 4 gateway
//! instances. Two ways to enforce "at most 40 at once":
//!
//! * **Local limits, no coordination** (the choice in this lesson): every
//!   instance enforces `40 / instances` on its own
//!   ([`local_limit`]). Nothing is shared on the call path, so the limiter
//!   cannot itself become the dependency that fails. The global limit is
//!   only *eventually* right: it depends on every instance knowing the
//!   current instance count. Scale from 4 to 8 instances and, until the new
//!   count reaches every instance, the dependency sees up to twice the
//!   intended concurrency ([`stale_local_overshoot`]). Adaptive limits close
//!   that gap on their own, because the overshoot shows up as latency.
//! * **A global semaphore** ([`GlobalSemaphore`]): one counter in a strongly
//!   consistent store (etcd, ZooKeeper, a database row), changed with
//!   compare-and-set on a version. Exact, but two store round trips before
//!   every call (read, then compare-and-set) and two after, more when
//!   another instance wrote in between, and the store is a shared fate for
//!   every instance: when it is slow, every call is slow. Worth it for a
//!   scarce resource with a hard cap (licence seats, a partner API quota),
//!   not for protecting latency.
//!
//! The anomaly the version prevents is the **lost update**: two instances
//! read "39 in flight", both decide there is room, both write 40, and 41
//! calls run ([`NaiveGlobalSemaphore`]).
//!
//! Author: Animesh Kumar Dubey

use std::sync::Mutex;

/// A value with a version, in a store that supports compare-and-set (the
/// shape of an etcd key's `mod_revision` or a row with a version column).
#[derive(Debug, Default)]
pub struct VersionedStore {
    inner: Mutex<(i64, u64)>,
}

/// The write lost: the version moved since it was read.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Conflict {
    /// The version now in the store.
    pub current: u64,
}

impl VersionedStore {
    /// A store holding 0 at version 0.
    pub fn new() -> Self {
        Self::default()
    }

    /// `(value, version)`.
    pub fn read(&self) -> (i64, u64) {
        *self.inner.lock().unwrap_or_else(|p| p.into_inner())
    }

    /// Write `value` only if the version is still `expected`; returns the
    /// new version.
    pub fn compare_and_set(&self, expected: u64, value: i64) -> Result<u64, Conflict> {
        let mut g = self.inner.lock().unwrap_or_else(|p| p.into_inner());
        if g.1 != expected {
            return Err(Conflict { current: g.1 });
        }
        *g = (value, g.1 + 1);
        Ok(g.1)
    }

    /// Write `value` whatever the version (last writer wins).
    pub fn write(&self, value: i64) -> u64 {
        let mut g = self.inner.lock().unwrap_or_else(|p| p.into_inner());
        *g = (value, g.1 + 1);
        g.1
    }
}

/// A global concurrency limit over a [`VersionedStore`], changed only with
/// compare-and-set.
pub struct GlobalSemaphore<'a> {
    store: &'a VersionedStore,
    limit: i64,
    /// Store round trips used (reads and writes), the cost of being exact.
    pub round_trips: u64,
}

impl<'a> GlobalSemaphore<'a> {
    /// At most `limit` permits across every user of `store`.
    pub fn new(store: &'a VersionedStore, limit: i64) -> Self {
        GlobalSemaphore {
            store,
            limit,
            round_trips: 0,
        }
    }

    /// Take a permit if the global count is below the limit.
    pub fn try_acquire(&mut self) -> bool {
        loop {
            let (n, v) = self.store.read();
            self.round_trips += 1;
            if n >= self.limit {
                return false;
            }
            self.round_trips += 1;
            if self.store.compare_and_set(v, n + 1).is_ok() {
                return true;
            }
        }
    }

    /// Return a permit.
    pub fn release(&mut self) {
        loop {
            let (n, v) = self.store.read();
            self.round_trips += 2;
            if self.store.compare_and_set(v, n - 1).is_ok() {
                return;
            }
        }
    }
}

/// The broken version, split into its two steps so a test (or the
/// scenario) can interleave two instances: read, decide, then write without
/// checking the version.
pub struct NaiveGlobalSemaphore<'a> {
    store: &'a VersionedStore,
    limit: i64,
}

impl<'a> NaiveGlobalSemaphore<'a> {
    /// At most `limit` permits (in intent).
    pub fn new(store: &'a VersionedStore, limit: i64) -> Self {
        NaiveGlobalSemaphore { store, limit }
    }

    /// Step 1: read the count and decide. Returns the value to write, or
    /// `None` when full.
    pub fn decide(&self) -> Option<i64> {
        let (n, _) = self.store.read();
        (n < self.limit).then_some(n + 1)
    }

    /// Step 2: write the decided value (last writer wins).
    pub fn commit(&self, value: i64) {
        self.store.write(value);
    }
}

/// The per-instance share of a global limit (at least 1).
pub fn local_limit(global: usize, instances: usize) -> usize {
    (global / instances.max(1)).max(1)
}

/// The concurrency the dependency can see when `actual` instances each
/// still use the limit computed for `believed` instances.
pub fn stale_local_overshoot(global: usize, believed: usize, actual: usize) -> usize {
    local_limit(global, believed) * actual
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compare_and_set_rejects_a_stale_version() {
        let s = VersionedStore::new();
        assert_eq!(s.compare_and_set(0, 5), Ok(1));
        assert_eq!(s.compare_and_set(0, 6), Err(Conflict { current: 1 }));
        assert_eq!(s.read(), (5, 1));
        assert_eq!(s.write(7), 2);
    }

    #[test]
    fn global_semaphore_never_exceeds_its_limit() {
        let s = VersionedStore::new();
        let mut a = GlobalSemaphore::new(&s, 3);
        let mut b = GlobalSemaphore::new(&s, 3);
        let got: Vec<bool> = (0..5)
            .map(|i| {
                if i % 2 == 0 {
                    a.try_acquire()
                } else {
                    b.try_acquire()
                }
            })
            .collect();
        assert_eq!(got, vec![true, true, true, false, false]);
        assert_eq!(s.read().0, 3);
        a.release();
        assert!(b.try_acquire());
        assert!(a.round_trips > 0 && b.round_trips > 0);
    }

    #[test]
    fn global_semaphore_under_threads() {
        let s = VersionedStore::new();
        let admitted = std::sync::atomic::AtomicUsize::new(0);
        std::thread::scope(|sc| {
            for _ in 0..8 {
                sc.spawn(|| {
                    let mut g = GlobalSemaphore::new(&s, 10);
                    for _ in 0..50 {
                        if g.try_acquire() {
                            admitted.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
                        }
                    }
                });
            }
        });
        // Nobody releases, so exactly the limit was handed out.
        assert_eq!(admitted.into_inner(), 10);
        assert_eq!(s.read().0, 10);
    }

    #[test]
    fn naive_read_then_write_loses_an_update() {
        let s = VersionedStore::new();
        s.write(39);
        let (a, b) = (
            NaiveGlobalSemaphore::new(&s, 40),
            NaiveGlobalSemaphore::new(&s, 40),
        );
        let (da, db) = (a.decide(), b.decide());
        assert_eq!((da, db), (Some(40), Some(40)), "both see room");
        a.commit(da.unwrap());
        b.commit(db.unwrap());
        // 41 calls run, the store says 40.
        assert_eq!(s.read().0, 40);
    }

    #[test]
    fn stale_instance_count_overshoots() {
        assert_eq!(local_limit(40, 4), 10);
        assert_eq!(local_limit(3, 8), 1);
        assert_eq!(stale_local_overshoot(40, 4, 8), 80);
        assert_eq!(stale_local_overshoot(40, 8, 8), 40);
    }
}
