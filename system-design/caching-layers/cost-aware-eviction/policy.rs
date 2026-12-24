//! The interface every eviction policy implements, and the list of policies.
//!
//! A policy decides *which keys stay*; it does not hold values. It is told
//! about three things: a read of a key it holds, a new item, and a removal.
//!
//! The read is split in two on purpose. [`EvictionPolicy::touch`] takes a
//! shared reference, so many threads can run it under a read lock.
//! [`EvictionPolicy::hit`] takes an exclusive one. SIEVE and S3-FIFO do all
//! their hit work in `touch`; LRU, W-TinyLFU and GDSF must reorder a
//! structure, so `touch` answers [`Touch::Exclusive`] and the caller has to
//! take the write lock and call `hit`. That makes "locks per hit" something
//! this lesson counts instead of claims.
//!
//! Author: Animesh Kumar Dubey

use crate::gdsf::{Aging, CostModel, Gdsf};
use crate::lru::Lru;
use crate::s3fifo::S3Fifo;
use crate::sieve::Sieve;
use crate::tinylfu::WTinyLfu;

/// What a policy knows about a cached object.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Item {
    /// The object's id.
    pub key: u64,
    /// Bytes it occupies.
    pub size: u64,
    /// Database time it takes to rebuild it, in microseconds.
    pub cost_us: u64,
}

impl Item {
    /// An item.
    pub fn new(key: u64, size: u64, cost_us: u64) -> Self {
        Item { key, size, cost_us }
    }
}

/// What a read did under the shared reference.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Touch {
    /// The key is not cached.
    Miss,
    /// Hit, and nothing more to do. `wrote` tells whether a counter changed.
    Shared {
        /// True if the item's counter byte was written.
        wrote: bool,
    },
    /// Hit, but the policy has to reorder: call [`EvictionPolicy::hit`].
    Exclusive,
}

/// One queue of a policy, for the step-by-step example and `/inspect`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Queue {
    /// Its name, for example `small`.
    pub name: &'static str,
    /// `(key, counter)` from the newest to the oldest.
    pub items: Vec<(u64, u8)>,
}

/// An eviction policy over a byte budget.
pub trait EvictionPolicy: Send + Sync {
    /// Its name in reports.
    fn name(&self) -> &'static str;
    /// The byte budget.
    fn capacity(&self) -> u64;
    /// Bytes held.
    fn used(&self) -> u64;
    /// Items held.
    fn len(&self) -> usize;
    /// True if nothing is held.
    fn is_empty(&self) -> bool {
        self.len() == 0
    }
    /// Read `key`: the part that needs only a shared reference.
    fn touch(&self, key: u64) -> Touch;
    /// The part of a hit that needs an exclusive reference. Does nothing if
    /// the key left between `touch` and this call.
    fn hit(&mut self, _key: u64) {}
    /// Add an item that is not cached. Returns every item that has no room
    /// any more, which may include `item` itself: a policy may refuse it.
    fn insert(&mut self, item: Item) -> Vec<Item>;
    /// Drop `key` (its row changed). Returns whether it was cached.
    fn remove(&mut self, key: u64) -> bool;
    /// Queue steps spent looking for victims: hand moves and reinsertions.
    fn search_steps(&self) -> u64 {
        0
    }
    /// The queues, newest item first.
    fn queues(&self) -> Vec<Queue>;
    /// The key under the hand (SIEVE only).
    fn hand(&self) -> Option<u64> {
        None
    }
}

/// The policies this lesson compares.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PolicyKind {
    /// Least recently used.
    Lru,
    /// A 1% window, a segmented LRU and a frequency filter between them.
    WTinyLfu,
    /// One FIFO queue, one bit, one moving hand.
    Sieve,
    /// A small and a main FIFO queue plus a queue of recently evicted keys.
    S3Fifo,
    /// Priority = clock + reads x rebuild cost / size.
    Gdsf,
}

impl PolicyKind {
    /// Every policy, in the order of the report tables.
    pub const ALL: [PolicyKind; 5] = [
        PolicyKind::Lru,
        PolicyKind::WTinyLfu,
        PolicyKind::Sieve,
        PolicyKind::S3Fifo,
        PolicyKind::Gdsf,
    ];

    /// The name used in reports and on the command line.
    pub fn as_str(self) -> &'static str {
        match self {
            PolicyKind::Lru => "lru",
            PolicyKind::WTinyLfu => "w-tinylfu",
            PolicyKind::Sieve => "sieve",
            PolicyKind::S3Fifo => "s3-fifo",
            PolicyKind::Gdsf => "gdsf",
        }
    }

    /// The policy called `name`.
    pub fn parse(name: &str) -> Option<PolicyKind> {
        PolicyKind::ALL.into_iter().find(|k| k.as_str() == name)
    }

    /// Build it with a budget of `capacity` bytes. `expected_items` sizes
    /// the frequency sketch of W-TinyLFU; the others ignore it.
    pub fn build(self, capacity: u64, expected_items: usize) -> Box<dyn EvictionPolicy> {
        match self {
            PolicyKind::Lru => Box::new(Lru::new(capacity)),
            PolicyKind::WTinyLfu => Box::new(WTinyLfu::new(capacity, expected_items)),
            PolicyKind::Sieve => Box::new(Sieve::new(capacity)),
            PolicyKind::S3Fifo => Box::new(S3Fifo::new(capacity)),
            PolicyKind::Gdsf => Box::new(Gdsf::new(capacity, CostModel::DbTime, Aging::Full)),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::rng::{unit, SplitMix64};
    use std::collections::HashSet;

    #[test]
    fn names_round_trip() {
        for k in PolicyKind::ALL {
            assert_eq!(PolicyKind::parse(k.as_str()), Some(k));
            assert_eq!(k.build(100, 10).name(), k.as_str());
        }
        assert_eq!(PolicyKind::parse("fifo"), None);
    }

    /// The contract every policy must keep, checked against a plain set on
    /// a random script of reads, inserts and removals with mixed sizes.
    #[test]
    fn every_policy_keeps_its_budget_and_reports_every_departure() {
        for kind in PolicyKind::ALL {
            let mut p = kind.build(5_000, 50);
            assert!(p.is_empty());
            let mut held: HashSet<u64> = HashSet::new();
            let mut rng = SplitMix64::new(11);
            let item = |k: u64| Item::new(k, 1 + (unit(k, 1) * 600.0) as u64, 1 + k % 7);
            for step in 0..20_000 {
                let r = rng.next_f64();
                let key = (r * r * 400.0) as u64;
                match p.touch(key) {
                    Touch::Miss => {
                        assert!(!held.contains(&key), "{} lost {key}", p.name());
                        held.insert(key);
                        for gone in p.insert(item(key)) {
                            assert!(held.remove(&gone.key), "{} at {step}", p.name());
                            assert_eq!(gone, item(gone.key));
                        }
                    }
                    Touch::Shared { .. } => assert!(held.contains(&key)),
                    Touch::Exclusive => {
                        assert!(held.contains(&key));
                        p.hit(key);
                    }
                }
                if step % 13 == 0 {
                    assert_eq!(p.remove(key), held.remove(&key), "{}", p.name());
                }
                assert!(p.used() <= p.capacity(), "{} at {step}", p.name());
                assert_eq!(p.len(), held.len(), "{} at {step}", p.name());
            }
            let bytes: u64 = held.iter().map(|&k| item(k).size).sum();
            assert_eq!(p.used(), bytes, "{}", p.name());
            let listed: HashSet<u64> = p
                .queues()
                .iter()
                .filter(|q| q.name != "ghost")
                .flat_map(|q| q.items.iter().map(|&(k, _)| k))
                .collect();
            assert_eq!(listed, held, "{}", p.name());
        }
    }

    #[test]
    fn an_item_larger_than_the_cache_is_refused_and_evicts_nothing() {
        for kind in PolicyKind::ALL {
            let mut p = kind.build(100, 10);
            assert!(p.insert(Item::new(1, 60, 5)).is_empty());
            let big = Item::new(2, 101, 1_000_000);
            assert_eq!(p.insert(big), [big], "{}", p.name());
            assert_ne!(p.touch(1), Touch::Miss, "{}", p.name());
        }
    }

    #[test]
    fn a_late_hit_on_a_removed_key_changes_nothing() {
        for kind in PolicyKind::ALL {
            let mut p = kind.build(100, 10);
            p.insert(Item::new(1, 10, 5));
            assert!(p.remove(1));
            p.hit(1);
            assert!(!p.remove(1));
            assert_eq!((p.used(), p.len()), (0, 0), "{}", p.name());
        }
    }
}
