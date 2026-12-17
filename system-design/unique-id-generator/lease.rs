//! Worker numbers from leases on a coordination store (ZooKeeper, etcd,
//! Consul, a database row with a TTL).
//!
//! A Snowflake fleet stays duplicate-free only if no two live processes use
//! the same `(datacenter, worker)` pair. Hard-coding the pair in config works
//! until someone copies a config, autoscaling starts a twentieth pod, or a
//! process that everybody thought was dead wakes up. A lease makes the
//! assignment safe:
//!
//! 1. **Acquire**: the store gives the lowest free worker number with a TTL
//!    and a *fencing token* (a revision number that only goes up).
//! 2. **Renew** every TTL/3. A renewal with an old token is refused
//!    ([`LeaseError::Fenced`]): someone else holds the number now.
//! 3. **Expire**: a process that stops renewing (crash, partition, a 30 s
//!    GC pause) loses the number after the TTL, and the store may hand it
//!    to another process.
//! 4. **Fence by timestamp**: the next holder gets `valid_from` = the old
//!    lease's expiry, and every node refuses to issue an ID whose timestamp
//!    is at or after its own lease's expiry ([`crate::node::IdNode`]).
//!    So the old holder's IDs all carry timestamps below the boundary and
//!    the new holder's all carry timestamps at or above it. Even a process
//!    that wakes from a pause and finishes a request it started before the
//!    pause cannot collide, because the check is on the ID's own timestamp,
//!    not on when the ID leaves the process.
//! 5. **Release** on a clean shutdown, telling the store the first
//!    timestamp it did *not* use, so the next holder can start at once
//!    instead of waiting for the TTL.
//!
//! **Consistency.** The store must be linearizable (a compare-and-set on a
//! revision, as etcd and ZooKeeper give). [`LeaseStore::claim_from_snapshot`]
//! shows what an eventually consistent store allows: two processes read a
//! stale replica, both see worker 3 free, both write, and both issue the
//! same IDs. The tests and `leases.json` show it.
//!
//! **When the store is unreachable** a holder keeps issuing until its
//! lease's expiry (renewals fail and are retried with jittered backoff),
//! then refuses; a new process cannot start at all. That is the price of
//! never issuing a duplicate: the store is a dependency for *starting* and
//! for *staying up longer than one TTL*, not for each ID.
//!
//! Author: Animesh Kumar Dubey

use crate::rng::{Rng, SplitMix64};
use std::fmt;

/// A granted lease on one worker number.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Lease {
    /// The worker number.
    pub worker: u64,
    /// Fencing token: the store's revision when this lease was granted.
    pub token: u64,
    /// Who holds it.
    pub owner: String,
    /// First Unix ms the holder may put in an ID.
    pub valid_from_ms: u64,
    /// First Unix ms it may not (renewals move it).
    pub expires_ms: u64,
}

/// Why the store said no.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum LeaseError {
    /// The store cannot be reached (partition, outage, timeout).
    Unavailable,
    /// Every worker number is held.
    NoFreeWorker,
    /// The lease is no longer this holder's (expired or reassigned).
    Fenced {
        /// The worker number.
        worker: u64,
        /// The holder's (old) token.
        token: u64,
    },
}

impl fmt::Display for LeaseError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            LeaseError::Unavailable => write!(f, "coordination store unreachable"),
            LeaseError::NoFreeWorker => write!(f, "no free worker number"),
            LeaseError::Fenced { worker, token } => {
                write!(
                    f,
                    "lease on worker {worker} (token {token}) is no longer held"
                )
            }
        }
    }
}

impl std::error::Error for LeaseError {}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Grant {
    owner: String,
    token: u64,
    expires_ms: u64,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
struct Slot {
    holder: Option<Grant>,
    /// No ID with this worker number carries a timestamp at or above this
    /// (the latest expiry granted, or what the last holder released).
    fence_ms: u64,
}

/// A stale copy of the lease table, as a lagging replica would serve it.
#[derive(Debug, Clone)]
pub struct Snapshot(Vec<Slot>);

/// Counters for the store.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct StoreStats {
    /// Leases granted.
    pub acquired: u64,
    /// Renewals granted.
    pub renewed: u64,
    /// Renewals refused with `Fenced`.
    pub fenced: u64,
    /// Calls refused because the store was unreachable.
    pub unavailable: u64,
    /// Leases released early.
    pub released: u64,
}

/// An in-memory, linearizable lease table for `capacity` worker numbers.
/// Every call takes the store's own time (`now_ms`, Unix ms).
#[derive(Debug)]
pub struct LeaseStore {
    ttl_ms: u64,
    slots: Vec<Slot>,
    revision: u64,
    reachable: bool,
    stats: StoreStats,
}

impl LeaseStore {
    /// A store for worker numbers `0..capacity` with leases of `ttl_ms`.
    pub fn new(capacity: u64, ttl_ms: u64) -> Self {
        LeaseStore {
            ttl_ms: ttl_ms.max(1),
            slots: vec![Slot::default(); capacity as usize],
            revision: 0,
            reachable: true,
            stats: StoreStats::default(),
        }
    }

    /// The lease length.
    pub fn ttl_ms(&self) -> u64 {
        self.ttl_ms
    }
    /// Take the store down (or bring it back).
    pub fn set_reachable(&mut self, up: bool) {
        self.reachable = up;
    }
    /// Whether calls currently get through.
    pub fn is_reachable(&self) -> bool {
        self.reachable
    }
    /// Counters.
    pub fn stats(&self) -> &StoreStats {
        &self.stats
    }
    /// Worker numbers held by a live lease at `now_ms`.
    pub fn held(&self, now_ms: u64) -> usize {
        self.slots
            .iter()
            .filter(|s| s.holder.as_ref().is_some_and(|g| g.expires_ms > now_ms))
            .count()
    }
    /// The owner of `worker` at `now_ms`, if any.
    pub fn owner(&self, worker: u64, now_ms: u64) -> Option<&str> {
        self.slots
            .get(worker as usize)?
            .holder
            .as_ref()
            .filter(|g| g.expires_ms > now_ms)
            .map(|g| g.owner.as_str())
    }

    fn check(&mut self) -> Result<(), LeaseError> {
        if self.reachable {
            Ok(())
        } else {
            self.stats.unavailable += 1;
            Err(LeaseError::Unavailable)
        }
    }

    fn grant(&mut self, worker: usize, owner: &str, now_ms: u64) -> Lease {
        self.revision += 1;
        let slot = &mut self.slots[worker];
        let valid_from_ms = slot.fence_ms;
        let expires_ms = (now_ms + self.ttl_ms).max(valid_from_ms + 1);
        slot.holder = Some(Grant {
            owner: owner.to_string(),
            token: self.revision,
            expires_ms,
        });
        slot.fence_ms = expires_ms;
        self.stats.acquired += 1;
        Lease {
            worker: worker as u64,
            token: self.revision,
            owner: owner.to_string(),
            valid_from_ms,
            expires_ms,
        }
    }

    /// Lease the lowest free worker number (compare-and-set: two callers
    /// can never get the same one).
    pub fn acquire(&mut self, owner: &str, now_ms: u64) -> Result<Lease, LeaseError> {
        self.check()?;
        let free = self
            .slots
            .iter()
            .position(|s| s.holder.as_ref().is_none_or(|g| g.expires_ms <= now_ms))
            .ok_or(LeaseError::NoFreeWorker)?;
        Ok(self.grant(free, owner, now_ms))
    }

    /// Extend a lease by one TTL from `now_ms`. Refused with `Fenced` when
    /// the token is not the current holder's or the lease has expired.
    pub fn renew(&mut self, lease: &Lease, now_ms: u64) -> Result<Lease, LeaseError> {
        self.check()?;
        let ttl = self.ttl_ms;
        let slot = &mut self.slots[lease.worker as usize];
        match &mut slot.holder {
            Some(g) if g.token == lease.token && g.expires_ms > now_ms => {
                g.expires_ms = g.expires_ms.max(now_ms + ttl);
                slot.fence_ms = slot.fence_ms.max(g.expires_ms);
                self.stats.renewed += 1;
                Ok(Lease {
                    expires_ms: g.expires_ms,
                    ..lease.clone()
                })
            }
            _ => {
                self.stats.fenced += 1;
                Err(LeaseError::Fenced {
                    worker: lease.worker,
                    token: lease.token,
                })
            }
        }
    }

    /// Give a lease back on a clean shutdown. `issued_below_ms` is the first
    /// Unix ms the holder did not use (its last ID's timestamp + 1); the
    /// next holder may start there.
    pub fn release(&mut self, lease: &Lease, issued_below_ms: u64) -> Result<(), LeaseError> {
        self.check()?;
        let slot = &mut self.slots[lease.worker as usize];
        match &slot.holder {
            Some(g) if g.token == lease.token => {
                slot.holder = None;
                slot.fence_ms = issued_below_ms.max(lease.valid_from_ms);
                self.stats.released += 1;
                Ok(())
            }
            _ => Err(LeaseError::Fenced {
                worker: lease.worker,
                token: lease.token,
            }),
        }
    }

    /// The table as a replica sees it now; it goes stale as the leader moves on.
    pub fn snapshot(&self) -> Snapshot {
        Snapshot(self.slots.clone())
    }

    /// **The anomaly, on purpose.** Read the lowest free number from a
    /// stale replica and write the grant blindly (last writer wins), as an
    /// eventually consistent store without compare-and-set would. Two
    /// callers that read the same snapshot get the same number.
    pub fn claim_from_snapshot(
        &mut self,
        view: &Snapshot,
        owner: &str,
        now_ms: u64,
    ) -> Result<Lease, LeaseError> {
        self.check()?;
        let free = view
            .0
            .iter()
            .position(|s| s.holder.as_ref().is_none_or(|g| g.expires_ms <= now_ms))
            .ok_or(LeaseError::NoFreeWorker)?;
        // The stale view's fence, too: the writer cannot see newer grants.
        self.slots[free].fence_ms = view.0[free].fence_ms;
        Ok(self.grant(free, owner, now_ms))
    }
}

/// Exponential backoff with "full jitter": wait a random time between 0 and
/// `min(cap, base * 2^attempt)`. The randomness spreads out the retries of
/// a whole fleet that lost the store at the same moment, so they do not
/// return as one synchronized retry storm.
#[derive(Debug, Clone)]
pub struct Backoff {
    base_ms: u64,
    cap_ms: u64,
    attempt: u32,
    rng: SplitMix64,
}

impl Backoff {
    /// Backoff from `base_ms` up to `cap_ms`, jitter seeded by `seed`.
    pub fn new(base_ms: u64, cap_ms: u64, seed: u64) -> Self {
        Backoff {
            base_ms: base_ms.max(1),
            cap_ms: cap_ms.max(1),
            attempt: 0,
            rng: SplitMix64::new(seed),
        }
    }
    /// The delay before the next retry (at least 1 ms).
    pub fn next_delay(&mut self) -> u64 {
        let ceiling = self
            .base_ms
            .saturating_mul(1 << self.attempt.min(20))
            .min(self.cap_ms);
        self.attempt += 1;
        1 + self.rng.next_u64() % ceiling
    }
    /// Start over after a success.
    pub fn reset(&mut self) {
        self.attempt = 0;
    }
}

/// What a keeper's tick did.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum KeeperEvent {
    /// Nothing due yet.
    Idle,
    /// A new lease (apply it to the node).
    Acquired(Lease),
    /// The lease was extended (apply the new expiry).
    Renewed(Lease),
    /// The store did not answer; the next try is at this time.
    RetryAt(u64),
    /// The lease is gone (stop issuing; a new one is tried next tick).
    Fenced,
}

/// Counters for one keeper.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct KeeperStats {
    /// Leases acquired.
    pub acquired: u64,
    /// Renewals that worked.
    pub renewed: u64,
    /// Calls that failed (unreachable or no free worker).
    pub failures: u64,
    /// Times the lease was fenced off.
    pub fenced: u64,
}

/// The client side of a lease: acquire, renew every TTL/3, retry with
/// jittered backoff, notice when fenced.
#[derive(Debug)]
pub struct LeaseKeeper {
    owner: String,
    lease: Option<Lease>,
    next_try_ms: u64,
    backoff: Backoff,
    stats: KeeperStats,
}

impl LeaseKeeper {
    /// A keeper for `owner`; `seed` makes its retry jitter repeatable.
    pub fn new(owner: &str, seed: u64) -> Self {
        LeaseKeeper {
            owner: owner.to_string(),
            lease: None,
            next_try_ms: 0,
            backoff: Backoff::new(50, 2_000, seed),
            stats: KeeperStats::default(),
        }
    }
    /// The lease held, if any.
    pub fn lease(&self) -> Option<&Lease> {
        self.lease.as_ref()
    }
    /// Counters.
    pub fn stats(&self) -> &KeeperStats {
        &self.stats
    }
    /// The owner name.
    pub fn owner(&self) -> &str {
        &self.owner
    }

    /// Do whatever is due at `now_ms` (store time).
    pub fn tick(&mut self, store: &mut LeaseStore, now_ms: u64) -> KeeperEvent {
        if now_ms < self.next_try_ms {
            return KeeperEvent::Idle;
        }
        let every = (store.ttl_ms() / 3).max(1);
        let result = match &self.lease {
            None => store.acquire(&self.owner, now_ms),
            Some(l) => store.renew(l, now_ms),
        };
        match result {
            Ok(l) => {
                self.backoff.reset();
                self.next_try_ms = now_ms + every;
                let ev = if self.lease.is_none() {
                    self.stats.acquired += 1;
                    KeeperEvent::Acquired(l.clone())
                } else {
                    self.stats.renewed += 1;
                    KeeperEvent::Renewed(l.clone())
                };
                self.lease = Some(l);
                ev
            }
            Err(LeaseError::Fenced { .. }) => {
                self.stats.fenced += 1;
                self.lease = None;
                self.next_try_ms = now_ms;
                KeeperEvent::Fenced
            }
            Err(_) => {
                self.stats.failures += 1;
                self.next_try_ms = now_ms + self.backoff.next_delay();
                KeeperEvent::RetryAt(self.next_try_ms)
            }
        }
    }

    /// Give the lease back (clean shutdown). `issued_below_ms` as in
    /// [`LeaseStore::release`].
    pub fn release(
        &mut self,
        store: &mut LeaseStore,
        issued_below_ms: u64,
    ) -> Result<(), LeaseError> {
        match self.lease.take() {
            Some(l) => store.release(&l, issued_below_ms),
            None => Ok(()),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn acquire_gives_the_lowest_free_number_with_rising_tokens() {
        let mut s = LeaseStore::new(3, 1_000);
        let a = s.acquire("a", 0).unwrap();
        let b = s.acquire("b", 0).unwrap();
        let c = s.acquire("c", 0).unwrap();
        assert_eq!((a.worker, b.worker, c.worker), (0, 1, 2));
        assert!(a.token < b.token && b.token < c.token);
        assert_eq!((a.valid_from_ms, a.expires_ms), (0, 1_000));
        assert_eq!(s.acquire("d", 999), Err(LeaseError::NoFreeWorker));
        assert_eq!(s.held(999), 3);
        // At 1,000 ms every lease has expired: "d" gets worker 0.
        let d = s.acquire("d", 1_000).unwrap();
        assert_eq!((d.worker, d.valid_from_ms), (0, 1_000));
        assert_eq!(s.owner(0, 1_000), Some("d"));
        assert_eq!(s.owner(1, 1_000), None);
    }

    #[test]
    fn renewal_extends_and_a_stale_token_is_fenced() {
        let mut s = LeaseStore::new(1, 1_000);
        let a = s.acquire("a", 0).unwrap();
        let a2 = s.renew(&a, 300).unwrap();
        assert_eq!(a2.expires_ms, 1_300);
        // "a" pauses past its expiry; "b" takes the number.
        let b = s.acquire("b", 1_400).unwrap();
        assert_eq!((b.worker, b.valid_from_ms), (0, 1_300));
        let e = s.renew(&a2, 1_500).unwrap_err();
        assert_eq!(
            e,
            LeaseError::Fenced {
                worker: 0,
                token: a.token
            }
        );
        assert!(e.to_string().contains("no longer held"));
        assert_eq!(s.stats().fenced, 1);
        // Expired but not yet reassigned is also fenced: re-acquire instead.
        let mut s = LeaseStore::new(1, 100);
        let a = s.acquire("a", 0).unwrap();
        assert!(s.renew(&a, 100).is_err());
    }

    #[test]
    fn release_lets_the_next_holder_start_at_once() {
        let mut s = LeaseStore::new(1, 10_000);
        let a = s.acquire("a", 0).unwrap();
        s.release(&a, 42).unwrap();
        let b = s.acquire("b", 50).unwrap();
        assert_eq!(b.valid_from_ms, 42, "not 10,000: no waiting for the TTL");
        assert!(s.release(&a, 60).is_err(), "a stale release is refused");
        assert_eq!(s.stats().released, 1);
    }

    #[test]
    fn an_unreachable_store_refuses_everything() {
        let mut s = LeaseStore::new(2, 1_000);
        let a = s.acquire("a", 0).unwrap();
        s.set_reachable(false);
        assert!(!s.is_reachable());
        assert_eq!(s.acquire("b", 1), Err(LeaseError::Unavailable));
        assert_eq!(s.renew(&a, 1), Err(LeaseError::Unavailable));
        assert_eq!(s.release(&a, 1), Err(LeaseError::Unavailable));
        assert_eq!(s.stats().unavailable, 3);
    }

    /// The anomaly an eventually consistent store allows: two processes read
    /// the same stale replica and both claim worker 0.
    #[test]
    fn stale_replica_claims_hand_out_the_same_worker_twice() {
        let mut s = LeaseStore::new(4, 1_000);
        let view = s.snapshot();
        let a = s.claim_from_snapshot(&view, "a", 0).unwrap();
        let b = s.claim_from_snapshot(&view, "b", 0).unwrap();
        assert_eq!((a.worker, b.worker), (0, 0), "both think they own worker 0");
        // The linearizable path never does.
        let mut s = LeaseStore::new(4, 1_000);
        let (a, b) = (s.acquire("a", 0).unwrap(), s.acquire("b", 0).unwrap());
        assert_ne!(a.worker, b.worker);
        let mut full = LeaseStore::new(0, 10);
        assert!(full.claim_from_snapshot(&full.snapshot(), "x", 0).is_err());
    }

    #[test]
    fn backoff_is_jittered_bounded_and_repeatable() {
        let mut a = Backoff::new(50, 2_000, 7);
        let mut b = Backoff::new(50, 2_000, 7);
        let delays: Vec<u64> = (0..10).map(|_| a.next_delay()).collect();
        assert_eq!(delays, (0..10).map(|_| b.next_delay()).collect::<Vec<_>>());
        for (i, d) in delays.iter().enumerate() {
            let ceiling = (50u64 << i).min(2_000);
            assert!((1..=ceiling).contains(d), "attempt {i}: {d}");
        }
        let distinct: std::collections::HashSet<_> = delays.iter().collect();
        assert!(distinct.len() > 5, "jitter spreads the retries: {delays:?}");
        a.reset();
        assert!(a.next_delay() <= 50);
    }

    #[test]
    fn keeper_renews_retries_and_notices_fencing() {
        let mut s = LeaseStore::new(1, 900);
        let mut k = LeaseKeeper::new("a", 1);
        assert!(matches!(k.tick(&mut s, 0), KeeperEvent::Acquired(_)));
        assert_eq!(k.tick(&mut s, 100), KeeperEvent::Idle);
        assert!(matches!(k.tick(&mut s, 300), KeeperEvent::Renewed(l) if l.expires_ms == 1_200));
        s.set_reachable(false);
        let KeeperEvent::RetryAt(at) = k.tick(&mut s, 600) else {
            panic!()
        };
        assert!(at > 600 && at <= 650);
        assert_eq!(k.stats().failures, 1);
        s.set_reachable(true);
        // Too late: the lease expired at 1,200 while the store was away.
        assert_eq!(k.tick(&mut s, 1_300), KeeperEvent::Fenced);
        assert!(k.lease().is_none());
        assert!(
            matches!(k.tick(&mut s, 1_300), KeeperEvent::Acquired(l) if l.valid_from_ms == 1_200)
        );
        k.release(&mut s, 1_350).unwrap();
        assert!(k.release(&mut s, 1_350).is_ok(), "nothing to release");
        assert_eq!(
            (
                k.owner(),
                k.stats().acquired,
                k.stats().renewed,
                k.stats().fenced
            ),
            ("a", 2, 1, 1)
        );
        for e in [LeaseError::Unavailable, LeaseError::NoFreeWorker] {
            assert!(!e.to_string().is_empty());
        }
    }
}
