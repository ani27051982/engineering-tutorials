//! The semaphore bulkhead as a deterministic state machine, and the
//! per-tenant cap that sits in front of it.
//!
//! A [`Bulkhead`] is a concurrency limit with a short FIFO queue:
//!
//! ```text
//! try_acquire(call)   in_flight < limit            -> Run       (permit taken)
//!                     limit reached, queue has room -> Queued    (waits, FIFO)
//!                     limit reached, queue full     -> Rejected  (fail fast)
//! release(sample)     frees the permit, feeds the sample to the limit,
//!                     and hands it to the oldest queued call that is still
//!                     alive (callers whose deadline passed are dropped)
//! ```
//!
//! The limit is a [`Limit`]: fixed (the classic bulkhead) or adaptive
//! (AIMD, gradient). When an adaptive limit shrinks below the number of
//! calls in flight, nothing is cancelled: new calls are refused until
//! enough calls finish.
//!
//! The state machine has no threads and no clock: calls are values of any
//! type `T` and time is whatever the caller says. The simulation in
//! [`crate::sim`] drives it on a virtual clock; [`crate::semaphore`] is the
//! same idea for real threads.
//!
//! A [`TenantLimiter`] caps how many of a pool's permits one tenant may hold
//! at once, as a share of the pool's current limit. Without it, a tenant
//! that sends ten times more traffic than everyone else simply takes ten
//! times more of every pool.
//!
//! Author: Animesh Kumar Dubey

use crate::limit::Limit;
use std::collections::{BTreeMap, VecDeque};

/// Why a call was not admitted.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum Reason {
    /// Every permit is taken and the queue is full.
    Full,
    /// The tenant already holds its share of the pool.
    TenantCap,
    /// The call waited in the queue past its deadline.
    QueueTimeout,
    /// The worker has no free thread at all (shared thread cap).
    Threads,
}

impl Reason {
    /// A stable label for metrics and JSON.
    pub fn as_str(self) -> &'static str {
        match self {
            Reason::Full => "full",
            Reason::TenantCap => "tenant_cap",
            Reason::QueueTimeout => "queue_timeout",
            Reason::Threads => "threads",
        }
    }
}

/// The outcome of [`Bulkhead::try_acquire`].
#[derive(Debug, PartialEq, Eq)]
pub enum Admit<T> {
    /// A permit was taken: run the call now.
    Run(T),
    /// The call waits in the queue; [`Bulkhead::release`] will return it.
    Queued,
    /// Not admitted; the call is handed back.
    Rejected(T, Reason),
}

/// One finished call, fed to the limit.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Sample {
    /// Round-trip time of the call in microseconds.
    pub rtt_us: u64,
    /// True for a timeout or a refusal by the dependency.
    pub dropped: bool,
}

/// Counters kept by a bulkhead.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Stats {
    /// Calls that got a permit (directly or after queueing).
    pub admitted: u64,
    /// Calls that had to wait in the queue.
    pub queued: u64,
    /// Calls refused because the pool and the queue were full.
    pub rejected_full: u64,
    /// Queued calls dropped because their deadline passed while waiting.
    pub expired: u64,
    /// Permits released.
    pub released: u64,
    /// Most calls in flight at once.
    pub peak_in_flight: usize,
    /// Longest queue.
    pub peak_queue: usize,
}

/// A semaphore bulkhead with a bounded FIFO queue and a pluggable limit.
pub struct Bulkhead<T> {
    name: String,
    limit: Box<dyn Limit>,
    in_flight: usize,
    max_queue: usize,
    queue: VecDeque<T>,
    stats: Stats,
}

impl<T> Bulkhead<T> {
    /// A bulkhead called `name` with this limit and at most `max_queue`
    /// waiting calls (0 = fail fast).
    pub fn new(name: &str, limit: Box<dyn Limit>, max_queue: usize) -> Self {
        Bulkhead {
            name: name.to_string(),
            limit,
            in_flight: 0,
            max_queue,
            queue: VecDeque::new(),
            stats: Stats::default(),
        }
    }

    /// The bulkhead's name (the dependency it protects).
    pub fn name(&self) -> &str {
        &self.name
    }

    /// The current limit.
    pub fn limit(&self) -> usize {
        self.limit.limit()
    }

    /// Which kind of limit (`fixed`, `aimd`, `gradient`).
    pub fn limit_kind(&self) -> &'static str {
        self.limit.name()
    }

    /// Calls holding a permit.
    pub fn in_flight(&self) -> usize {
        self.in_flight
    }

    /// Calls waiting.
    pub fn queued(&self) -> usize {
        self.queue.len()
    }

    /// The queue bound.
    pub fn max_queue(&self) -> usize {
        self.max_queue
    }

    /// Counters.
    pub fn stats(&self) -> &Stats {
        &self.stats
    }

    /// True when a new call would not run at once.
    pub fn is_saturated(&self) -> bool {
        self.in_flight >= self.limit()
    }

    /// Admit, queue or reject `call`.
    pub fn try_acquire(&mut self, call: T) -> Admit<T> {
        // A queued call must never be overtaken by a newcomer: only run at
        // once when nobody is waiting.
        if self.in_flight < self.limit() && self.queue.is_empty() {
            self.take_permit();
            return Admit::Run(call);
        }
        if self.queue.len() < self.max_queue {
            self.queue.push_back(call);
            self.stats.queued += 1;
            self.stats.peak_queue = self.stats.peak_queue.max(self.queue.len());
            return Admit::Queued;
        }
        self.stats.rejected_full += 1;
        Admit::Rejected(call, Reason::Full)
    }

    fn take_permit(&mut self) {
        self.in_flight += 1;
        self.stats.admitted += 1;
        self.stats.peak_in_flight = self.stats.peak_in_flight.max(self.in_flight);
    }

    /// Release one permit (feeding `sample` to the limit) and return the
    /// queued calls that may run now, oldest first. Usually zero or one,
    /// but more when an adaptive limit just grew.
    pub fn release(&mut self, sample: Option<Sample>) -> Vec<T> {
        self.release_where(sample, |_| true).0
    }

    /// Like [`Bulkhead::release`], but queued calls for which `alive`
    /// returns false (their caller already gave up) are dropped instead of
    /// run; they come back in the second list.
    pub fn release_where(
        &mut self,
        sample: Option<Sample>,
        alive: impl FnMut(&T) -> bool,
    ) -> (Vec<T>, Vec<T>) {
        assert!(self.in_flight > 0, "release without a permit");
        if let Some(s) = sample {
            // The limit wants the concurrency the call saw; the count
            // before this release includes the call itself.
            self.limit.on_sample(s.rtt_us, self.in_flight, s.dropped);
        }
        self.in_flight -= 1;
        self.stats.released += 1;
        self.promote(alive)
    }

    /// Hand free permits to queued calls (oldest first). Called by
    /// `release`; also useful after an adaptive limit grows on its own.
    pub fn promote(&mut self, mut alive: impl FnMut(&T) -> bool) -> (Vec<T>, Vec<T>) {
        let (mut run, mut dead) = (Vec::new(), Vec::new());
        while self.in_flight < self.limit() {
            let Some(call) = self.queue.pop_front() else {
                break;
            };
            if alive(&call) {
                self.take_permit();
                run.push(call);
            } else {
                self.stats.expired += 1;
                dead.push(call);
            }
        }
        (run, dead)
    }

    /// Remove every queued call (for example at shutdown).
    pub fn drain_queue(&mut self) -> Vec<T> {
        self.queue.drain(..).collect()
    }
}

/// Caps the permits one tenant may hold in a pool at
/// `max(1, floor(share * pool_limit))`.
///
/// Used in front of a [`Bulkhead`]: `try_enter` before `try_acquire`,
/// `leave` when the call ends (or is rejected by the pool).
#[derive(Debug, Clone)]
pub struct TenantLimiter<K: Ord + Clone> {
    share: f64,
    held: BTreeMap<K, usize>,
    rejected: u64,
}

impl<K: Ord + Clone> TenantLimiter<K> {
    /// A limiter that lets one tenant hold at most `share` (0 to 1) of a
    /// pool.
    pub fn new(share: f64) -> Self {
        TenantLimiter {
            share: share.clamp(0.0, 1.0),
            held: BTreeMap::new(),
            rejected: 0,
        }
    }

    /// The most permits one tenant may hold in a pool of `pool_limit`.
    pub fn cap(&self, pool_limit: usize) -> usize {
        ((self.share * pool_limit as f64) as usize).max(1)
    }

    /// Count one more call for `tenant`, unless it is at its cap.
    pub fn try_enter(&mut self, tenant: &K, pool_limit: usize) -> bool {
        let cap = self.cap(pool_limit);
        let n = self.held.entry(tenant.clone()).or_insert(0);
        if *n >= cap {
            self.rejected += 1;
            return false;
        }
        *n += 1;
        true
    }

    /// One call of `tenant` ended.
    pub fn leave(&mut self, tenant: &K) {
        if let Some(n) = self.held.get_mut(tenant) {
            *n -= 1;
            if *n == 0 {
                self.held.remove(tenant);
            }
        }
    }

    /// Calls `tenant` holds now.
    pub fn held(&self, tenant: &K) -> usize {
        self.held.get(tenant).copied().unwrap_or(0)
    }

    /// Tenants holding at least one call.
    pub fn active_tenants(&self) -> usize {
        self.held.len()
    }

    /// The most calls any one tenant holds.
    pub fn max_held(&self) -> usize {
        self.held.values().copied().max().unwrap_or(0)
    }

    /// Calls refused by the cap.
    pub fn rejected(&self) -> u64 {
        self.rejected
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::limit::{FixedLimit, Limit};

    fn fixed(n: usize, q: usize) -> Bulkhead<u32> {
        Bulkhead::new("dep", Box::new(FixedLimit(n)), q)
    }

    #[test]
    fn runs_then_queues_then_rejects() {
        let mut b = fixed(2, 1);
        assert_eq!(b.try_acquire(1), Admit::Run(1));
        assert_eq!(b.try_acquire(2), Admit::Run(2));
        assert_eq!(b.try_acquire(3), Admit::Queued);
        assert_eq!(b.try_acquire(4), Admit::Rejected(4, Reason::Full));
        assert!(b.is_saturated());
        assert_eq!((b.in_flight(), b.queued()), (2, 1));
        assert_eq!(b.release(None), vec![3]);
        assert_eq!((b.in_flight(), b.queued()), (2, 0));
        assert_eq!(b.release(None), Vec::<u32>::new());
        assert_eq!(b.in_flight(), 1);
        let s = b.stats();
        assert_eq!(
            (s.admitted, s.queued, s.rejected_full, s.released),
            (3, 1, 1, 2)
        );
        assert_eq!((s.peak_in_flight, s.peak_queue), (2, 1));
        assert_eq!(
            (b.name(), b.limit_kind(), b.max_queue()),
            ("dep", "fixed", 1)
        );
    }

    #[test]
    fn queue_is_fifo_and_newcomers_do_not_overtake() {
        let mut b = fixed(1, 3);
        assert_eq!(b.try_acquire(1), Admit::Run(1));
        for i in 2..=4 {
            assert_eq!(b.try_acquire(i), Admit::Queued);
        }
        assert_eq!(b.release(None), vec![2]);
        assert_eq!(b.release(None), vec![3]);
        // A slot frees while 4 waits; 5 arrives later and must queue behind 4.
        assert_eq!(b.try_acquire(5), Admit::Queued);
        assert_eq!(b.release(None), vec![4]);
        assert_eq!(b.release(None), vec![5]);
    }

    #[test]
    fn expired_callers_are_skipped() {
        let mut b = fixed(1, 3);
        b.try_acquire(1);
        b.try_acquire(2);
        b.try_acquire(3);
        let (run, dead) = b.release_where(None, |c| *c != 2);
        assert_eq!((run, dead), (vec![3], vec![2]));
        assert_eq!(b.stats().expired, 1);
        assert_eq!(b.drain_queue(), Vec::<u32>::new());
    }

    #[test]
    fn samples_reach_the_limit() {
        struct Count(usize, usize);
        impl Limit for Count {
            fn limit(&self) -> usize {
                self.0
            }
            fn on_sample(&mut self, _: u64, in_flight: usize, dropped: bool) {
                self.1 = in_flight;
                if !dropped {
                    self.0 += 1;
                }
            }
            fn name(&self) -> &'static str {
                "count"
            }
        }
        let mut b: Bulkhead<u32> = Bulkhead::new("x", Box::new(Count(1, 0)), 5);
        b.try_acquire(1);
        b.try_acquire(2);
        b.try_acquire(3);
        // The limit grows from 1 to 2 on this sample, so two queued calls run.
        let run = b.release(Some(Sample {
            rtt_us: 10,
            dropped: false,
        }));
        assert_eq!(run, vec![2, 3]);
        assert_eq!(b.in_flight(), 2);
    }

    #[test]
    #[should_panic(expected = "release without a permit")]
    fn release_without_permit_panics() {
        fixed(1, 0).release(None);
    }

    #[test]
    fn tenant_cap_is_a_share_of_the_pool() {
        let mut t: TenantLimiter<&str> = TenantLimiter::new(0.25);
        assert_eq!((t.cap(16), t.cap(2)), (4, 1));
        for _ in 0..4 {
            assert!(t.try_enter(&"noisy", 16));
        }
        assert!(!t.try_enter(&"noisy", 16));
        assert!(t.try_enter(&"quiet", 16));
        assert_eq!(
            (t.held(&"noisy"), t.max_held(), t.active_tenants()),
            (4, 4, 2)
        );
        t.leave(&"noisy");
        assert!(t.try_enter(&"noisy", 16));
        t.leave(&"quiet");
        t.leave(&"unknown");
        assert_eq!((t.active_tenants(), t.rejected()), (1, 1));
    }
}
